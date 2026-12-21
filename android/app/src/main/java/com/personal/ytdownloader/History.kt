package com.personal.ytdownloader

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One finished download, remembered for Insights, Creators and the Library's thumbnails. */
data class DownloadRecord(
    val videoId: String,
    val title: String,
    val channel: String,
    val channelUrl: String,
    val duration: Double?,
    val format: String,       // MP4 / MKV / MP3
    val quality: String,
    val size: Long,
    val uri: String,          // the MediaStore file it was saved as
    val at: Long,             // when it finished (ms)
    val kind: ChannelTab = ChannelTab.VIDEOS,  // VIDEOS, SHORTS or LIVE
) {
    val thumb get() = if (videoId.isBlank()) "" else "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
    val isAudio get() = format == "MP3"

    fun toJson(): JSONObject = JSONObject()
        .put("id", videoId).put("title", title).put("channel", channel).put("channelUrl", channelUrl)
        .put("duration", duration ?: JSONObject.NULL).put("format", format).put("quality", quality)
        .put("size", size).put("uri", uri).put("at", at).put("kind", kind.name)

    companion object {
        fun from(o: JSONObject) = DownloadRecord(
            videoId = o.optString("id"), title = o.optString("title"), channel = o.optString("channel"),
            channelUrl = o.optString("channelUrl"),
            duration = if (o.isNull("duration")) null else o.optDouble("duration"),
            format = o.optString("format"), quality = o.optString("quality"), size = o.optLong("size"),
            uri = o.optString("uri"), at = o.optLong("at"),
            kind = runCatching { ChannelTab.valueOf(o.optString("kind")) }.getOrNull()
                // Older downloads didn't note it: anything up to a minute long is most likely a Short
                ?: if ((if (o.isNull("duration")) null else o.optDouble("duration"))?.let { it in 1.0..60.0 } == true) ChannelTab.SHORTS else ChannelTab.VIDEOS,
        )

        /** Video, Short or live stream, from what yt-dlp says about a download */
        fun kindOf(meta: JSONObject?): ChannelTab {
            if (meta == null) return ChannelTab.VIDEOS
            val live = meta.optString("live_status")
            val type = meta.optString("media_type")
            val dur = if (meta.isNull("duration")) 0.0 else meta.optDouble("duration", 0.0)
            val tall = meta.optInt("height") > meta.optInt("width") && meta.optInt("width") > 0
            return when {
                live in setOf("is_live", "was_live", "post_live") || type == "livestream" -> ChannelTab.LIVE
                type == "short" || meta.optString("original_url").contains("/shorts/") || (tall && dur in 1.0..180.0) -> ChannelTab.SHORTS
                else -> ChannelTab.VIDEOS
            }
        }
    }
}

/** A channel the user has downloaded from (built from the history). */
data class Creator(
    val name: String,
    val url: String,
    val count: Int,
    val lastAt: Long,
    val lastThumb: String,
    val videoIds: Set<String>,
    val size: Long,
    /** Downloads of each kind (videos, Shorts, live streams) */
    val counts: Map<ChannelTab, Int> = emptyMap(),
) {
    fun count(tab: ChannelTab) = counts[tab] ?: 0
}

/**
 * Everything the Insights and Creators screens use, kept only on this phone in the app's private
 * files (history.json and usage.json). Nothing is sent anywhere.
 */
object History {
    private lateinit var dir: File
    private val _records = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val records: StateFlow<List<DownloadRecord>> = _records

    /** Per day ("2026-12-18"): times the app was opened and seconds it was on screen. */
    private val _usage = MutableStateFlow<Map<String, Pair<Int, Long>>>(emptyMap())
    val usage: StateFlow<Map<String, Pair<Int, Long>>> = _usage

    private var shownSince = 0L

    fun init(context: Context) {
        dir = context.filesDir
        _records.value = runCatching {
            val arr = JSONArray(File(dir, "history.json").readText())
            (0 until arr.length()).map { DownloadRecord.from(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        _avatars.value = runCatching {
            val o = JSONObject(File(dir, "avatars.json").readText())
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrDefault(emptyMap())
        _usage.value = runCatching {
            val o = JSONObject(File(dir, "usage.json").readText())
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { it.getInt(0) to it.getLong(1) } }
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun add(r: DownloadRecord) {
        _records.value = _records.value + r
        save()
    }

    @Synchronized
    fun clear() {
        _records.value = emptyList()
        _usage.value = emptyMap()
        save(); saveUsage()
    }

    /**
     * Browsing a channel's Shorts or Live tab tells us for sure which saved files are Shorts or
     * streams, so older downloads (saved before the app noted this) get sorted correctly too.
     */
    @Synchronized
    fun learnKind(ids: Collection<String>, kind: ChannelTab) {
        val set = ids.toSet()
        if (set.isEmpty() || _records.value.none { it.videoId in set && it.kind != kind }) return
        _records.value = _records.value.map { if (it.videoId in set) it.copy(kind = kind) else it }
        save()
    }

    private fun save() {
        val arr = JSONArray()
        _records.value.forEach { arr.put(it.toJson()) }
        File(dir, "history.json").writeText(arr.toString())
    }

    // ------------------------------------------------------------------ creator pictures

    private val _avatars = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Channel link -> profile picture link, learned when a channel is browsed */
    val avatars: StateFlow<Map<String, String>> = _avatars

    @Synchronized
    fun setAvatar(channelUrl: String, image: String) {
        if (channelUrl.isBlank() || image.isBlank() || _avatars.value[channelUrl] == image) return
        _avatars.value = _avatars.value + (channelUrl to image)
        File(dir, "avatars.json").writeText(JSONObject(_avatars.value as Map<*, *>).toString())
    }

    // ------------------------------------------------------------------ app use

    fun today(): String = LocalDate.now().toString()

    @Synchronized
    fun appShown() {
        shownSince = System.currentTimeMillis()
        val d = today()
        val (opens, secs) = _usage.value[d] ?: (0 to 0L)
        _usage.value = _usage.value + (d to (opens + 1 to secs))
        saveUsage()
    }

    @Synchronized
    fun appHidden() {
        if (shownSince == 0L) return
        val secs = (System.currentTimeMillis() - shownSince) / 1000
        shownSince = 0L
        val d = today()
        val (opens, old) = _usage.value[d] ?: (0 to 0L)
        _usage.value = _usage.value + (d to (opens to old + secs.coerceIn(0, 6 * 3600)))
        saveUsage()
    }

    private fun saveUsage() {
        val o = JSONObject()
        // Keep about a year
        _usage.value.entries.sortedByDescending { it.key }.take(400).forEach { (k, v) ->
            o.put(k, JSONArray().put(v.first).put(v.second))
        }
        File(dir, "usage.json").writeText(o.toString())
    }

    // ------------------------------------------------------------------ derived

    fun creators(list: List<DownloadRecord>): List<Creator> =
        list.filter { it.channel.isNotBlank() }
            .groupBy { it.channelUrl.ifBlank { it.channel } }
            .map { (key, rs) ->
                val last = rs.maxBy { it.at }
                Creator(
                    name = last.channel, url = key.takeIf { it.startsWith("http") } ?: "",
                    count = rs.size, lastAt = last.at, lastThumb = last.thumb,
                    videoIds = rs.map { it.videoId }.toSet(), size = rs.sumOf { it.size },
                    counts = rs.groupingBy { it.kind }.eachCount(),
                )
            }
            .sortedByDescending { it.lastAt }

    fun dayOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
}
