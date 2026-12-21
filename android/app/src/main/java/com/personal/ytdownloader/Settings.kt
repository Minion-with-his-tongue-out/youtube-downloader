package com.personal.ytdownloader

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Scope(val label: String) { SINGLE("Single video"), PLAYLIST("Playlist"), CHANNEL("Channel") }
enum class Format(val label: String, val short: String) {
    MP4("MP4 (video + audio)", "MP4"), MKV("MKV (video + audio)", "MKV"), MP3("MP3 (audio only)", "MP3")
}
enum class Quality(val label: String) { LOWEST("Lowest"), MEDIAN("Median"), HIGHEST("Highest") }
enum class ChannelTab(val label: String, val suffix: String) {
    EVERYTHING("Everything", ""), VIDEOS("Videos", "/videos"), SHORTS("Shorts", "/shorts"),
    LIVE("Live", "/streams"), RELEASES("Releases", "/releases")
}
enum class ThemeMode(val label: String) { LIGHT("Light"), SYSTEM("System"), DARK("Dark") }

/** Same choices as the desktop app's settings.json, kept in Android's SharedPreferences. */
data class Settings(
    val scope: Scope = Scope.SINGLE,
    val channelTab: ChannelTab = ChannelTab.EVERYTHING,
    val format: Format = Format.MP4,
    val quality: Quality = Quality.MEDIAN,
    val subs: Boolean = false,
    val subLangs: String = "en",
    val autoSubs: Boolean = false,
    val subsInside: Boolean = true,
    val cooldown: Boolean = true,
    val wifiOnly: Boolean = false,
    val autoUpdate: Boolean = true,
    val nightly: Boolean = false,
    val theme: ThemeMode = ThemeMode.DARK,
    val accent: String = "violet",
    val lastUpdateCheck: Long = 0L,
    /** Minimalist mode: plain cards, no thumbnails, no charts */
    val minimal: Boolean = false,
    /** Videos keep playing (sound only, with controls in the notification bar) when you leave the app or lock the screen */
    val backgroundPlay: Boolean = true,
)

object SettingsStore {
    private const val PREFS = "settings"
    private val _state = MutableStateFlow(Settings())
    val state: StateFlow<Settings> = _state
    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        val p = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = Settings()
        fun <T : Enum<T>> e(values: Array<T>, key: String, def: T) =
            values.firstOrNull { it.name == p.getString(key, def.name) } ?: def
        _state.value = Settings(
            scope = e(Scope.values(), "scope", d.scope),
            channelTab = e(ChannelTab.values(), "channelTab", d.channelTab),
            format = e(Format.values(), "format", d.format),
            quality = e(Quality.values(), "quality", d.quality),
            subs = p.getBoolean("subs", d.subs),
            subLangs = p.getString("subLangs", d.subLangs) ?: d.subLangs,
            autoSubs = p.getBoolean("autoSubs", d.autoSubs),
            subsInside = p.getBoolean("subsInside", d.subsInside),
            cooldown = p.getBoolean("cooldown", d.cooldown),
            wifiOnly = p.getBoolean("wifiOnly", d.wifiOnly),
            autoUpdate = p.getBoolean("autoUpdate", d.autoUpdate),
            nightly = p.getBoolean("nightly", d.nightly),
            theme = e(ThemeMode.values(), "theme", d.theme),
            accent = p.getString("accent", d.accent) ?: d.accent,
            lastUpdateCheck = p.getLong("lastUpdateCheck", 0L),
            minimal = p.getBoolean("minimal", d.minimal),
            backgroundPlay = p.getBoolean("backgroundPlay", d.backgroundPlay),
        )
    }

    fun update(change: (Settings) -> Settings) {
        val s = change(_state.value)
        _state.value = s
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("scope", s.scope.name).putString("channelTab", s.channelTab.name)
            .putString("format", s.format.name).putString("quality", s.quality.name)
            .putBoolean("subs", s.subs).putString("subLangs", s.subLangs)
            .putBoolean("autoSubs", s.autoSubs).putBoolean("subsInside", s.subsInside)
            .putBoolean("cooldown", s.cooldown).putBoolean("wifiOnly", s.wifiOnly)
            .putBoolean("autoUpdate", s.autoUpdate).putBoolean("nightly", s.nightly)
            .putString("theme", s.theme.name).putString("accent", s.accent)
            .putLong("lastUpdateCheck", s.lastUpdateCheck).putBoolean("minimal", s.minimal).putBoolean("backgroundPlay", s.backgroundPlay)
            .apply()
    }
}
