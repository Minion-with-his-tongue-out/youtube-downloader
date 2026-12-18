"""Download engine for the YouTube Downloader app (no user interface code here).

Holds the yt-dlp options, the background download worker, settings and update helpers.
The window lives in YouTubeDownloaderApp.pyw.
"""
import gc
import glob
import json
import os
import queue
import re
import socket
import subprocess
import sys
import threading
import time

import yt_dlp
from yt_dlp.utils import DownloadCancelled, sanitize_filename

APP_DIR = os.path.dirname(os.path.abspath(__file__))
SETTINGS_FILE = os.path.join(APP_DIR, 'settings.json')
APP_TITLE = 'YouTube Downloader'
APP_VERSION = '4.1'

# Speed-up plugin shared with the Android app: lets yt-dlp keep YouTube's prepared player
# script between videos instead of rebuilding it for every video (see the file for details).
try:
    if APP_DIR not in sys.path:
        sys.path.insert(0, APP_DIR)
    import yt_dlp_plugins.extractor.fast_jsc  # noqa: F401
except Exception:
    pass


def tidy_cache(days=14):
    """yt-dlp never removes old prepared player scripts (~5 MB each, a new one about weekly)."""
    folder = os.path.join(os.path.expanduser('~'), '.cache', 'yt-dlp', 'challenge-solver')
    cutoff = time.time() - days * 86400
    for path in glob.glob(os.path.join(folder, 'player*')):
        try:
            if os.path.getmtime(path) < cutoff:
                os.remove(path)
        except OSError:
            pass

DEFAULT_SETTINGS = {
    'download_dir': os.path.join(os.path.expanduser('~'), 'Downloads'),
    'scope': 'Single video',
    'channel_tab': 'Everything',
    'format': 'MP4 (video + audio)',
    'quality': 'Median',
    'reencode': None,  # None = decide from the old 'gpu_hevc' value (kept for older settings files)
    'gpu_hevc': True,
    'cooldown': True,
    'subs': False,
    'sub_langs': 'en',
    'auto_subs': False,
    'subs_inside': True,
    'parallel_parts': '4',
}

# How many 10 MB parts of one video to fetch at the same time. Browsers also open
# several connections, so 2-4 is normal traffic; 8 is the upper limit offered.
PARALLEL_CHOICES = ['1 (off)', '2', '4', '8']

SCOPES = ['Single video', 'Playlist', 'Channel']
CHANNEL_TABS = {'Everything': '', 'Videos': '/videos', 'Shorts': '/shorts',
                'Live': '/streams', 'Releases': '/releases'}
FORMATS = ['MP3 (audio only)', 'MP4 (video + audio)', 'MKV (video + audio)']
QUALITIES = ['Lowest', 'Median', 'Highest']

MP3_BITRATES = {'Lowest': '96', 'Median': '192', 'Highest': '320'}
MP4_FORMATS = {
    'Lowest': 'bestvideo[vcodec^=avc1][height<=360]+bestaudio[acodec^=mp4a]/best[vcodec^=avc1][height<=360]/best',
    'Median': 'bestvideo[vcodec^=avc1][height<=720]+bestaudio[acodec^=mp4a]/best[vcodec^=avc1][height<=720]/best',
    'Highest': 'bestvideo+bestaudio[acodec^=mp4a]/bestvideo+bestaudio/best',
}
# Re-encode choices. YouTube's own file is already tightly compressed, so "Off" is
# both the smallest and the best quality. The HEVC options are for phones/editors that
# need H.265: they use constant quality (like HandBrake's RF slider) on the NVIDIA GPU
# instead of the old fixed 15 Mbps, so file size follows how complex the video is.
# Measured on a 1080p sample: old 15 Mbps = 108 MB (VMAF 97.0), CQ 22 = 55 MB (VMAF 96.9),
# CQ 25 = 40 MB (VMAF 96.2). VMAF above ~95 is generally indistinguishable by eye.
REENCODE_OFF = 'Off (YouTube original, smallest)'
REENCODE_CHOICES = {
    REENCODE_OFF: None,
    'HEVC GPU - visually lossless': 22,
    'HEVC GPU - compact': 25,
}


def gpu_args(cq):
    # Preset p5 is ~35% faster than p6 on an RTX 4050 with no visible difference
    # (VMAF 96.8 vs 96.9 on a 1080p60 test clip). Frames stay on the GPU (see GPU_DECODE),
    # so the bit depth follows the source: 8-bit stays 8-bit, HDR stays 10-bit.
    return ['-c:v', 'hevc_nvenc', '-preset', 'p5', '-tune', 'hq', '-rc', 'vbr', '-cq', str(cq), '-b:v', '0',
            '-spatial_aq', '1', '-temporal_aq', '1', '-rc-lookahead', '32']


# Decode the downloaded video on the GPU too, so the CPU isn't the bottleneck;
# ffmpeg falls back to the CPU by itself for anything the GPU can't decode.
GPU_DECODE = ['-hwaccel', 'cuda', '-hwaccel_output_format', 'cuda']

# ----------------------------------------------------------------- helpers

def load_settings():
    settings = dict(DEFAULT_SETTINGS)
    try:
        with open(SETTINGS_FILE, encoding='utf-8') as f:
            settings.update(json.load(f))
    except (OSError, ValueError):
        pass
    return settings


def save_settings(settings):
    try:
        with open(SETTINGS_FILE, 'w', encoding='utf-8') as f:
            json.dump(settings, f, indent=2)
    except OSError:
        pass


def version_tuple(v):
    return tuple(int(p) for p in str(v).split('.') if p.isdigit())


def fetch_latest_ytdlp():
    """Latest stable yt-dlp release on PyPI (PyPI's 'version' field skips pre-releases)."""
    import urllib.request
    try:
        req = urllib.request.Request('https://pypi.org/pypi/yt-dlp/json',
                                     headers={'User-Agent': 'YouTubeDownloaderApp'})
        with urllib.request.urlopen(req, timeout=15) as r:
            return json.load(r)['info']['version']
    except Exception:
        return None


def pip_python():
    """python.exe of this app's .venv (pythonw.exe can't show pip output)."""
    return sys.executable.replace('pythonw.exe', 'python.exe')


def check_updates():
    """Returns {'ytdlp_current', 'ytdlp_latest', 'outdated': [{name, current, latest}]}.
    'outdated' lists every package in the app's private environment with a newer stable release."""
    result = {'ytdlp_current': yt_dlp.version.__version__, 'ytdlp_latest': fetch_latest_ytdlp(), 'outdated': []}
    try:
        r = subprocess.run([pip_python(), '-m', 'pip', 'list', '--outdated', '--format=json',
                            '--disable-pip-version-check'], capture_output=True, text=True, timeout=120,
                           creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        for p in json.loads(r.stdout or '[]'):
            if p['name'].lower() in ('pip', 'setuptools'):
                continue
            result['outdated'].append({'name': p['name'], 'current': p['version'], 'latest': p['latest_version']})
    except Exception:
        pass
    return result


def install_updates(packages):
    """Upgrade yt-dlp (with its helpers) and any other listed packages. Returns (ok, error_text)."""
    names = ['yt-dlp[default,curl-cffi]'] + [p for p in packages if p.lower() not in ('yt-dlp', 'yt_dlp')]
    r = subprocess.run([pip_python(), '-m', 'pip', 'install', '--upgrade', *names, '--quiet',
                        '--disable-pip-version-check'], capture_output=True, text=True,
                       creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    return r.returncode == 0, r.stderr[-800:]


def human_size(n):
    if n is None:
        return ''
    for unit in ('B', 'KB', 'MB', 'GB', 'TB'):
        if n < 1024 or unit == 'TB':
            return f'{n:.0f} {unit}' if unit == 'B' else f'{n:.1f} {unit}'
        n /= 1024


def folder_size(path):
    total = 0
    for root, _dirs, files in os.walk(path):
        for name in files:
            try:
                total += os.path.getsize(os.path.join(root, name))
            except OSError:
                pass
    return total


def normalise_channel_url(url, tab):
    url = url.rstrip('/')
    for suffix in ('/videos', '/shorts', '/streams', '/releases', '/live', '/featured', '/playlists'):
        if url.lower().endswith(suffix):
            url = url[:-len(suffix)]
    return url + CHANNEL_TABS.get(tab, '')


def build_options(job, hook, pp_hook, logger):
    """Turn a job's choices into yt-dlp options (same behaviour as the v2 script)."""
    opts = {
        'ffmpeg_location': APP_DIR,
        'ignoreerrors': True,
        'quiet': True,
        'noprogress': True,
        'progress_hooks': [hook],
        'postprocessor_hooks': [pp_hook],
        'logger': logger,
        'windowsfilenames': True,
        'paths': {'home': job['download_dir']},
        # YouTube needs a JavaScript runtime; yt-dlp only enables Deno by default
        'js_runtimes': {'deno': {}, 'node': {}},
    }
    parts = int(str(job.get('parallel_parts', '1')).split()[0])
    if parts > 1:
        # IDM-style: split each file into 10 MB ranges and fetch several at once.
        # 'dashy' is yt-dlp's built-in way to turn YouTube's files into such parts.
        opts['extractor_args'] = {'youtube': {'formats': ['dashy']}}
        opts['concurrent_fragment_downloads'] = min(parts, 8)
        opts['fragment_retries'] = 10
        # A part that still fails must fail the download (so it can resume later) instead of leaving a gap in the video
        opts['skip_unavailable_fragments'] = False
    # Cooldown = a pause BETWEEN playlist videos so YouTube doesn't block the session. It used to
    # apply to single videos too (5-15 s before the download + 1 s before each of ~7 requests),
    # which was most of the 'Reading video info...' wait. Picker lists pause in process_list.
    if job['cooldown'] and job['scope'] != 'Single video' and job.get('scan') is None:
        opts.update({'sleep_interval': 5, 'max_sleep_interval': 15})
    if job['scope'] == 'Single video':
        opts['noplaylist'] = True
        opts['outtmpl'] = os.path.join('Single_Videos', '%(title)s.%(ext)s')
    else:
        opts['noplaylist'] = False
        opts['outtmpl'] = os.path.join('%(uploader)s', '%(playlist_title)s', '%(title)s.%(ext)s')
        skip = job.get('skip_ids')
        if skip is not None:
            # The set is shared with the app, so un/ticking videos while the job runs still counts
            def not_skipped(info, incomplete=False):
                if info.get('id') in skip and info.get('_type', 'video') == 'video':
                    return 'You chose to skip this video'
                return None
            opts['match_filter'] = not_skipped

    if job['format'].startswith('MP3'):
        opts['format'] = 'bestaudio/best'
        opts['postprocessors'] = [{'key': 'FFmpegExtractAudio', 'preferredcodec': 'mp3',
                                   'preferredquality': MP3_BITRATES[job['quality']]}]
    else:
        container = 'mkv' if job['format'].startswith('MKV') else 'mp4'
        if job.get('subs') and job.get('subs_inside', True):
            # Subtitles are first embedded into an MKV; an MP4 is then rebuilt from it in one
            # pass (see wants_mp4/finish_mp4). Adding subtitles to an existing MP4 gave files
            # whose subtitles VLC showed out of sync.
            container = 'mkv'
        opts['format'] = MP4_FORMATS[job['quality']]
        opts['merge_output_format'] = container
        cq = REENCODE_CHOICES.get(job.get('reencode'))
        if cq:
            opts['postprocessors'] = [{'key': 'FFmpegVideoConvertor', 'preferedformat': container}]
            # Only the merge/convert steps re-encode (so subtitle steps stay quick copies)
            opts['postprocessor_args'] = {'merger': gpu_args(cq), 'videoconvertor': gpu_args(cq),
                                          'merger+ffmpeg_i1': GPU_DECODE, 'videoconvertor+ffmpeg_i1': GPU_DECODE}
        else:
            # No re-encode: just make sure the container is right (fast, keeps original size)
            opts['postprocessors'] = [{'key': 'FFmpegVideoRemuxer', 'preferedformat': container}]

    if job.get('subs'):
        langs = [l.strip() for l in job.get('sub_langs', '').replace(';', ',').split(',') if l.strip()]
        opts.update({
            'writesubtitles': True,
            'writeautomaticsub': job.get('auto_subs', False),
            'subtitleslangs': langs or ['en'],
            'subtitlesformat': 'srt/vtt/best',
        })
        # Subtitles are fetched as .srt first
        opts['postprocessors'].insert(0, {'key': 'FFmpegSubtitlesConvertor', 'format': 'srt', 'when': 'before_dl'})
        if job.get('subs_inside', True) and not job['format'].startswith('MP3'):
            # Put them inside the video as selectable tracks (not burnt in), then delete the .srt files
            opts['postprocessors'].append({'key': 'FFmpegEmbedSubtitle', 'already_have_subtitle': False})
    return opts


def scan_entries(url, limit=5000):
    """Quickly list the videos of a playlist or channel without downloading them
    (one light request per page of 100 videos, like opening the playlist in a browser)."""
    opts = {'quiet': True, 'no_warnings': True, 'skip_download': True, 'extract_flat': 'in_playlist',
            'playlistend': limit, 'ignoreerrors': True, 'js_runtimes': {'deno': {}, 'node': {}}}
    out, seen = [], set()

    def add(entries, section=''):
        for e in entries or []:
            if not e:
                continue
            # A channel's "Everything" page lists its Videos/Shorts/Live tabs as sub-playlists
            if e.get('_type') in ('playlist', 'url') and e.get('ie_key') == 'YoutubeTab' or e.get('entries'):
                if e.get('entries') is None:
                    with yt_dlp.YoutubeDL(opts) as ydl:
                        e = ydl.extract_info(e['url'], download=False) or {}
                add(e.get('entries'), e.get('title') or section)
                continue
            vid = e.get('id')
            if not vid or vid in seen:
                continue
            seen.add(vid)
            out.append({
                'id': vid,
                'title': e.get('title') or vid,
                'duration': e.get('duration'),
                'views': e.get('view_count'),
                'channel': e.get('channel') or e.get('uploader') or '',
                'live': e.get('live_status') in ('is_live', 'is_upcoming'),
                'short': '/shorts/' in (e.get('url') or ''),
                'thumb': f'https://i.ytimg.com/vi/{vid}/mqdefault.jpg',
                'section': section,
            })

    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(url, download=False) or {}
    if info.get('entries') is None:          # a single video, not a list
        add([info])
    else:
        add(info.get('entries'))
    return {'title': info.get('title') or '', 'channel': info.get('channel') or info.get('uploader') or '',
            'entries': out}


def list_subtitles(url):
    """Return [(code, label, is_auto)] of the subtitles YouTube offers for a video
    (for a playlist or channel, the first video is used as a sample)."""
    opts = {'quiet': True, 'no_warnings': True, 'skip_download': True, 'playlist_items': '1',
            'js_runtimes': {'deno': {}, 'node': {}}}
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(url, download=False)
    if info and info.get('entries') is not None:
        info = next((e for e in info['entries'] if e), None)
    if not info:
        return []
    out = []
    for code, tracks in sorted((info.get('subtitles') or {}).items()):
        if code == 'live_chat':
            continue
        name = next((t.get('name') for t in tracks if t.get('name')), code)
        out.append((code, f'{name}  [{code}]', False))
    for code, tracks in sorted((info.get('automatic_captions') or {}).items()):
        name = next((t.get('name') for t in tracks if t.get('name')), code)
        out.append((code, f'{name}  [{code}]  (auto-generated)', True))
    return out


# ----------------------------------------------------------------- download worker

def wants_mp4(job):
    return job['format'].startswith('MP4') and bool(job.get('subs')) and job.get('subs_inside', True)


def finish_mp4(path):
    """Rebuild an MKV with embedded subtitles as an MP4 (stream copy, a few seconds).
    Subtitle times are stored in milliseconds and packed next to their video, which VLC plays in sync.
    Returns the new path, or the MKV path if the rebuild failed (the MKV is then kept)."""
    if not path.lower().endswith('.mkv') or not os.path.exists(path):
        return path
    out = path[:-4] + '.mp4'
    tmp = out + '.part'
    ff = os.path.join(APP_DIR, 'ffmpeg.exe')
    codec = subprocess.run([os.path.join(APP_DIR, 'ffprobe.exe'), '-v', 'error', '-select_streams', 'v:0',
                            '-show_entries', 'stream=codec_name', '-of', 'csv=p=0', path],
                           capture_output=True, text=True, creationflags=0x08000000).stdout.strip()
    r = subprocess.run([ff, '-hide_banner', '-nostdin', '-y', '-loglevel', 'error', '-i', path, '-map', '0', '-c', 'copy',
                        '-c:s', 'mov_text', '-time_base:s', '1:1000', '-max_interleave_delta', '0',
                        *(['-tag:v', 'hvc1'] if codec == 'hevc' else []), '-movflags', '+faststart', '-f', 'mp4', tmp],
                       capture_output=True, text=True, creationflags=0x08000000)
    if r.returncode == 0 and os.path.exists(tmp):
        os.replace(tmp, out)
        _remove_quietly(path)
        return out
    _remove_quietly(tmp)
    return path


def _remove_quietly(path):
    for _attempt in range(10):
        try:
            if os.path.exists(path):
                os.remove(path)
            return
        except OSError:
            time.sleep(0.3)


def _probe_duration(path):
    try:
        out = subprocess.run([os.path.join(APP_DIR, 'ffprobe.exe'), '-v', 'error', '-show_entries', 'format=duration',
                              '-of', 'csv=p=0', path], capture_output=True, text=True, creationflags=0x08000000).stdout
        return float(out.strip())
    except Exception:
        return None


NETWORK_HINTS = ('getaddrinfo', 'name resolution', 'nodename nor servname', 'timed out', 'timeout',
                 'connection', 'network', 'unreachable', 'incompleteread', 'remote end closed', 'reset by peer',
                 'winerror 100', 'ssl', 'eof occurred', 'unable to download', 'giving up after', 'http error 5')


def online(timeout=3):
    for host in ('www.youtube.com', '1.1.1.1'):
        try:
            socket.create_connection((host, 443), timeout).close()
            return True
        except OSError:
            pass
    return False


def remove_leftovers(files):
    """Delete everything a failed/cancelled video left behind: .part pieces, .ytdl resume notes,
    the separate video/audio streams (.f399.mp4, .f140.m4a) and its subtitle files.
    Finished videos are never touched."""
    pats = set()
    for f in files:
        if not f:
            continue
        e = glob.escape(f)
        pats.update({e + '.part*', e + '.ytdl'})
        stem = re.sub(r'\.f\d+(-\d+)?\.[^.]+$', '', f)
        stem = re.sub(r'\.(temp|part)$', '', stem)
        if stem != f:  # f was one stream of a video that still had to be merged
            pats.add(e)
        s = glob.escape(os.path.splitext(stem)[0] if stem == f else stem)
        pats.update({s + '.f[0-9]*', s + '.temp.*', s + '.*.srt', s + '.*.vtt'})
    gc.collect()
    for _attempt in range(20):  # parallel parts may take a moment to close
        left = [x for pat in pats for x in glob.glob(pat)]
        for x in left:
            try:
                os.remove(x)
            except OSError:
                pass
        if not [x for pat in pats for x in glob.glob(pat)]:
            return
        time.sleep(0.5)


class QueueLogger:
    def __init__(self, events, job_id):
        self.events, self.job_id = events, job_id
        self.errors, self.defer = [], False

    def debug(self, msg):
        if msg.startswith('[download] Destination:') or msg.startswith('[download] Downloading item'):
            self.events.put(('log', self.job_id, msg))

    def info(self, msg):
        pass

    def warning(self, msg):
        self.events.put(('log', self.job_id, f'Warning: {msg}'))

    def error(self, msg):
        self.events.put(('log', self.job_id, msg))
        self.errors.append(msg)
        if not self.defer:  # the worker counts failures itself when it retries
            self.events.put(('failed_item', self.job_id, None))


class Downloader(threading.Thread):
    """Runs queued jobs one at a time and reports back through an event queue."""

    def __init__(self, events):
        super().__init__(daemon=True)
        self.events = events
        self.jobs = queue.Queue()
        self.cancel_current = threading.Event()
        self.paused = threading.Event()
        self.cancelled_ids = set()
        # Two lanes: this thread downloads; a second thread GPU-encodes finished downloads,
        # so the next video downloads while the previous one is being compressed.
        self.encq = queue.Queue()
        self.lock = threading.RLock()
        self.pending = {}       # job id -> downloads still waiting to be / being encoded
        self.dl_result = {}     # job id -> result of the download lane, once it is finished
        self.enc_failed = {}    # job id -> number of videos whose encode failed
        self.current_dl = None
        self.current_enc = None  # (job id, ffmpeg process)
        self.failures = {}       # (job id, key) -> files a failed video left behind, kept until the user decides
        threading.Thread(target=tidy_cache, daemon=True).start()

    # ---------------------------------------------------------------- lane control
    def busy(self):
        with self.lock:
            return self.current_dl is not None or not self.jobs.empty() or any(self.pending.values())

    def cancel(self, jid):
        """Cancel a job in whichever lane(s) it is in. Returns 'cancelling' if work has to stop first."""
        self.cancelled_ids.add(jid)
        working = False
        if self.current_dl == jid:
            self.cancel_current.set()
            working = True
        with self.lock:
            enc = self.current_enc
            if self.pending.get(jid):
                working = True
        if enc and enc[0] == jid:
            self._kill(enc[1])
        return 'cancelling' if working else 'cancelled'

    def stage_done(self, jid, result):
        with self.lock:
            self.dl_result[jid] = result
            self._maybe_finish(jid)

    def _maybe_finish(self, jid):
        if jid in self.dl_result and not self.pending.get(jid):
            r = self.dl_result.pop(jid)
            self.pending.pop(jid, None)
            if r == 'cancelled' or jid in self.cancelled_ids:
                self.events.put(('cancelled', jid, None))
            else:
                self.events.put(('done', jid, r or (1 if self.enc_failed.get(jid) else 0)))

    def queue_encode(self, job, path, cq, item):
        with self.lock:
            self.pending[job['id']] = self.pending.get(job['id'], 0) + 1
        self.encq.put((job, path, cq, item))
        if self.current_enc or self.encq.qsize() > 1:
            self.events.put(('encode', job['id'], {'waiting': True, 'name': os.path.basename(path), 'item': item}))

    @staticmethod
    def _proc_call(proc, fn):
        try:
            getattr(__import__('ctypes').windll.ntdll, fn)(int(proc._handle))
        except Exception:
            pass

    def _kill(self, proc):
        self._proc_call(proc, 'NtResumeProcess')
        try:
            proc.kill()
        except Exception:
            pass

    # ---------------------------------------------------------------- encode lane
    def encode_loop(self):
        while True:
            job, path, cq, item = self.encq.get()
            jid = job['id']
            try:
                if jid in self.cancelled_ids:
                    _remove_quietly(path)
                else:
                    self.encode_one(job, path, cq, item)
            except Exception as e:
                self.events.put(('log', jid, f'Encoding error: {e}'))
            finally:
                with self.lock:
                    self.current_enc = None
                    self.pending[jid] = self.pending.get(jid, 1) - 1
                    self._maybe_finish(jid)

    def encode_one(self, job, path, cq, item):
        jid, name = job['id'], os.path.basename(path)
        while self.paused.is_set() and jid not in self.cancelled_ids:
            time.sleep(0.2)
        mp4 = path.lower().endswith('.mp4')
        tmp = path + '.encoding'
        duration = _probe_duration(path)
        before = os.path.getsize(path)
        for gpu_decode in (GPU_DECODE, []):    # retry without GPU decoding if the card can't read it
            cmd = [os.path.join(APP_DIR, 'ffmpeg.exe'), '-hide_banner', '-nostdin', '-y', '-loglevel', 'error',
                   *gpu_decode, '-i', path, '-map', '0', '-c', 'copy', *gpu_args(cq),
                   *(['-tag:v', 'hvc1', '-movflags', '+faststart'] if mp4 else []),
                   '-f', 'mp4' if mp4 else 'matroska', '-progress', 'pipe:1', '-nostats', tmp]
            proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                                    creationflags=0x08000000)
            with self.lock:
                self.current_enc = (jid, proc)
            err = []
            threading.Thread(target=lambda: err.extend(proc.stderr.readlines()), daemon=True).start()
            last = 0.0
            for line in proc.stdout:
                if self.paused.is_set() and jid not in self.cancelled_ids:
                    self._proc_call(proc, 'NtSuspendProcess')
                    self.events.put(('encode', jid, {'paused': True, 'name': name, 'item': item}))
                    while self.paused.is_set() and jid not in self.cancelled_ids:
                        time.sleep(0.2)
                    self._proc_call(proc, 'NtResumeProcess')
                if line.startswith('out_time_us=') and duration:
                    now = time.monotonic()
                    if now - last >= 0.4:
                        last = now
                        try:
                            pct = min(99.9, int(line.split('=')[1]) / 1e6 / duration * 100)
                        except ValueError:
                            continue
                        self.events.put(('encode', jid, {'pct': pct, 'name': name, 'item': item}))
            proc.wait()
            if proc.returncode == 0 or jid in self.cancelled_ids:
                break
            _remove_quietly(tmp)
        if jid in self.cancelled_ids:
            _remove_quietly(tmp)
            _remove_quietly(path)
            return
        if proc.returncode == 0 and os.path.exists(tmp):
            os.replace(tmp, path)
            if wants_mp4(job):
                path = finish_mp4(path)
            self.events.put(('encode_done', jid, {'name': name, 'item': item}))
            self.events.put(('log', jid, f'Encoded: {name} ({human_size(before)} -> {human_size(os.path.getsize(path))})'))
        else:
            _remove_quietly(tmp)
            with self.lock:
                self.enc_failed[jid] = self.enc_failed.get(jid, 0) + 1
            if wants_mp4(job):
                finish_mp4(path)
            self.events.put(('failed_item', jid, None))
            self.events.put(('encode_done', jid, {'name': name, 'item': item, 'failed': True}))
            self.events.put(('log', jid, f'Encoding failed, kept the original download: {name}. {"".join(err)[-300:]}'))

    def wait_while_paused(self):
        """Holds the download in place while paused; returns as soon as it is resumed or cancelled."""
        while self.paused.is_set() and not self.cancel_current.is_set():
            time.sleep(0.2)

    def run(self):
        threading.Thread(target=self.encode_loop, daemon=True).start()
        while True:
            job = self.jobs.get()
            # Don't start the next job while the session is paused
            while self.paused.is_set() and job['id'] not in self.cancelled_ids:
                time.sleep(0.2)
            if job['id'] in self.cancelled_ids:
                continue
            self.cancel_current.clear()
            self.current_dl = job['id']
            try:
                self.process(job)
            finally:
                self.current_dl = None

    def process(self, job):
        jid = job['id']
        events = self.events
        state = {'last': 0.0}

        def hook(d):
            if self.paused.is_set():
                events.put(('paused', jid, None))
                self.wait_while_paused()
                if not self.cancel_current.is_set():
                    events.put(('resumed', jid, None))
            if self.cancel_current.is_set():
                raise DownloadCancelled('Cancelled by user')
            name = os.path.basename(d.get('filename') or '')
            info = d.get('info_dict') or {}
            idx, count = info.get('playlist_index'), info.get('n_entries') or info.get('playlist_count')
            item = state.get('item') or (f'[{idx}/{count}] ' if idx and count else '')
            if d['status'] in ('downloading', 'finished'):
                state.setdefault('files', set()).add(d.get('filename'))
                state['title'] = info.get('title') or state.get('title')
            if d['status'] == 'downloading':
                state['file'] = d.get('filename')
                now = time.monotonic()
                if now - state['last'] < 0.2:
                    return
                state['last'] = now
                total = d.get('total_bytes') or d.get('total_bytes_estimate')
                pct = (d.get('downloaded_bytes', 0) / total * 100) if total else 0
                speed = (d.get('_speed_str') or '').strip()
                eta = (d.get('_eta_str') or '').strip()
                events.put(('progress', jid, {'pct': pct, 'speed': speed, 'eta': eta, 'title': info.get('title'),
                                              'item': item.strip(), 'name': name}))
            elif d['status'] == 'finished':
                events.put(('progress', jid, {'pct': 100, 'speed': '', 'eta': '', 'title': info.get('title'),
                                              'item': item.strip(), 'name': name, 'processing': True}))
                events.put(('log', jid, f'Downloaded: {name}'))

        def pp_hook(d):
            if d['status'] == 'started' and self.paused.is_set():
                events.put(('paused', jid, None))
                self.wait_while_paused()
                if not self.cancel_current.is_set():
                    events.put(('resumed', jid, None))
            if self.cancel_current.is_set():
                raise DownloadCancelled('Cancelled by user')
            if d['status'] == 'started' and d.get('postprocessor') in ('FFmpegVideoConvertor', 'Merger', 'FFmpegExtractAudio'):
                label = {'FFmpegExtractAudio': 'Converting to MP3...',
                         'Merger': 'Merging video and audio...',
                         'FFmpegVideoConvertor': 'Converting video...'}[d['postprocessor']]
                if job['gpu_hevc'] and not cq and not job['format'].startswith('MP3') and d['postprocessor'] != 'FFmpegExtractAudio':
                    label = label[:-3] + ' (GPU HEVC)...'
                events.put(('status', jid, label))

        events.put(('status', jid, 'Reading video info...'))
        cancelled = False
        cq = None if job['format'].startswith('MP3') else REENCODE_CHOICES.get(job.get('reencode'))
        logger = QueueLogger(events, jid)
        logger.defer = True
        state['logger'] = logger
        try:
            if cq:
                # Download lane only merges (a quick copy); the GPU encode happens in the encode lane
                opts = build_options(dict(job, reencode=REENCODE_OFF), hook, pp_hook, logger)
                opts['post_hooks'] = [lambda path: self.queue_encode(job, path, cq, (state.get('item') or '').strip())]
            else:
                opts = build_options(job, hook, pp_hook, logger)
                if wants_mp4(job):
                    def to_mp4(path):
                        events.put(('status', jid, 'Saving as MP4...'))
                        finish_mp4(path)
                    opts['post_hooks'] = [to_mp4]
            if job.get('scan') is not None:
                ret = self.process_list(job, opts, state)
            else:
                if job['scope'] != 'Single video':
                    logger.defer = False  # yt-dlp walks the playlist itself here
                with yt_dlp.YoutubeDL(opts) as ydl:
                    ret = self.download_one(ydl, job['url'], jid, state, '') if logger.defer else ydl.download([job['url']])
            self.stage_done(jid, ret)
        except DownloadCancelled:
            cancelled = True
        except Exception as e:  # keep the worker alive whatever happens
            events.put(('log', jid, f'Error: {e}'))
            self.stage_done(jid, 1)

        if cancelled:
            # Clean up outside the 'except' block: the exception keeps yt-dlp's open
            # file handles alive, which would stop Windows from deleting the parts.
            remove_leftovers(state.get('files', ()))
            self.stage_done(jid, 'cancelled')

    def download_one(self, ydl, url, jid, state, prefix, key=None, title=None):
        """Download one video. If the connection drops, wait until it is back and carry on
        from where it stopped (yt-dlp resumes from its .part files). If it still fails,
        delete its leftover pieces and count it as failed."""
        logger = state['logger']
        state['files'], state['title'] = set(), title
        for attempt in range(1, 7):
            logger.errors = []
            ydl._download_retcode = 0  # yt-dlp keeps the first error code for the rest of the session
            r = ydl.download([url])
            if self.cancel_current.is_set():
                raise DownloadCancelled('Cancelled by user')
            if not r:
                return 0
            text = ' '.join(logger.errors).lower()
            if attempt == 6 or not (any(h in text for h in NETWORK_HINTS) or not online()):
                break
            if not online():
                self.events.put(('status', jid, f'{prefix}No internet connection. Waiting for it to come back...'))
                self.events.put(('log', jid, 'Connection lost. The download will continue when the internet is back.'))
                while not online():
                    for _ in range(15):
                        if self.cancel_current.is_set():
                            raise DownloadCancelled('Cancelled by user')
                        time.sleep(0.2)
                self.events.put(('log', jid, 'Connection is back. Continuing the download.'))
            else:
                time.sleep(min(30, 5 * attempt))  # brief network hiccup: short pause, then retry
            self.wait_while_paused()
            self.events.put(('status', jid, f'{prefix}Resuming download (try {attempt + 1})...'))
        # Keep its pieces and ask the user whether to try again or skip it (the queue carries on meanwhile)
        key = key or url
        self.failures[(jid, key)] = set(state.get('files', ()))
        reason = next((m for m in reversed(logger.errors) if 'Got error' not in m), (logger.errors or [''])[-1])
        reason = re.sub(r'^ERROR:\s*(\[[^\]]+\]\s*)?(\S+:\s)?', '', reason)[:220]
        if any(h in reason.lower() for h in NETWORK_HINTS) and 'sign in' not in reason.lower():
            reason = f'The connection kept failing (tried {attempt} times).'
        self.events.put(('failed_item', jid, None))
        self.events.put(('item_failed', jid, {'key': key, 'url': url, 'title': state.get('title') or url, 'reason': reason}))
        return r

    def discard_failure(self, jid, key):
        files = self.failures.pop((jid, key), None)
        if files:
            threading.Thread(target=remove_leftovers, args=(files,), daemon=True).start()

    def keep_failure(self, jid, key):
        """The user chose to retry: the pieces stay so the new attempt resumes from them."""
        self.failures.pop((jid, key), None)

    def cooldown(self, jid, prefix):
        """Pause 5-15 s between playlist videos (never before the first), showing a countdown."""
        import random
        until = time.monotonic() + random.uniform(5, 15)
        while (left := until - time.monotonic()) > 0:
            if self.cancel_current.is_set():
                raise DownloadCancelled('Cancelled by user')
            self.wait_while_paused()
            self.events.put(('status', jid, f'{prefix}Cooldown: next video in {int(left) + 1} s'))
            time.sleep(min(0.5, left))

    def process_list(self, job, opts, state):
        """Download a scanned playlist/channel video by video, so unticked videos are skipped
        instantly and changes made in the picker while it runs still count."""
        scan, skip, jid = job['scan'], job['skip_ids'], job['id']
        folder = [sanitize_filename(scan.get('channel') or '', restricted=False) or '%(uploader)s',
                  sanitize_filename(scan.get('title') or '', restricted=False) or 'Playlist']
        opts = dict(opts, outtmpl=os.path.join(*folder, '%(title)s.%(ext)s'), noplaylist=True)
        opts.pop('match_filter', None)
        entries, ret, failed, started = scan['entries'], 0, 0, False
        with yt_dlp.YoutubeDL(opts) as ydl:
            for n, e in enumerate(entries, 1):
                if self.cancel_current.is_set():
                    raise DownloadCancelled('Cancelled by user')
                self.wait_while_paused()
                if e['id'] in skip:
                    continue
                wanted = len(entries) - len(skip)
                done = sum(1 for x in entries[:n] if x['id'] not in skip)
                state['item'] = f'[{done}/{wanted}] '
                if job.get('cooldown') and started:
                    self.cooldown(jid, f'Item {done}/{wanted}: ')
                started = True
                self.events.put(('status', jid, f'Item {done}/{wanted}: reading video info...'))
                r = self.download_one(ydl, f'https://www.youtube.com/watch?v={e["id"]}', jid, state, f'Item {done}/{wanted}: ',
                                      key=e['id'], title=e.get('title'))
                if r:
                    ret, failed = r, failed + 1
        return ret
