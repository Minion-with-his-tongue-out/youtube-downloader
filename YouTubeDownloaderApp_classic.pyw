"""YouTube Downloader - standalone desktop app.

Download tab: queue videos, playlists or channel sections as MP3 or MP4.
Library tab: browse, open, rename, move and delete what you've downloaded.

Runs from its own virtual environment (.venv) next to this file.
"""
import gc
import glob
import json
import os
import queue
import shutil
import subprocess
import sys
import threading
import time
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

import yt_dlp
from yt_dlp.utils import DownloadCancelled

try:
    from send2trash import send2trash
except ImportError:  # fall back to permanent delete only if the package is missing
    send2trash = None

APP_DIR = os.path.dirname(os.path.abspath(__file__))
SETTINGS_FILE = os.path.join(APP_DIR, 'settings.json')
APP_TITLE = 'YouTube Downloader'
APP_VERSION = '3.4'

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
REENCODE_OFF = 'Off - keep YouTube original (smallest)'
REENCODE_CHOICES = {
    REENCODE_OFF: None,
    'HEVC GPU - visually lossless': 22,
    'HEVC GPU - compact': 25,
}


def gpu_args(cq):
    return ['-c:v', 'hevc_nvenc', '-preset', 'p6', '-tune', 'hq', '-rc', 'vbr', '-cq', str(cq), '-b:v', '0',
            '-spatial_aq', '1', '-temporal_aq', '1', '-rc-lookahead', '32',
            '-pix_fmt', 'yuv420p']  # Samsung-friendly colour space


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
    if job['cooldown']:
        opts.update({'sleep_interval': 5, 'max_sleep_interval': 15, 'sleep_interval_requests': 1})

    if job['scope'] == 'Single video':
        opts['noplaylist'] = True
        opts['outtmpl'] = os.path.join('Single_Videos', '%(title)s.%(ext)s')
    else:
        opts['noplaylist'] = False
        opts['outtmpl'] = os.path.join('%(uploader)s', '%(playlist_title)s', '%(title)s.%(ext)s')

    if job['format'].startswith('MP3'):
        opts['format'] = 'bestaudio/best'
        opts['postprocessors'] = [{'key': 'FFmpegExtractAudio', 'preferredcodec': 'mp3',
                                   'preferredquality': MP3_BITRATES[job['quality']]}]
    else:
        container = 'mkv' if job['format'].startswith('MKV') else 'mp4'
        opts['format'] = MP4_FORMATS[job['quality']]
        opts['merge_output_format'] = container
        cq = REENCODE_CHOICES.get(job.get('reencode'))
        if cq:
            opts['postprocessors'] = [{'key': 'FFmpegVideoConvertor', 'preferedformat': container}]
            # Only the merge/convert steps re-encode (so subtitle steps stay quick copies)
            opts['postprocessor_args'] = {'merger': gpu_args(cq), 'videoconvertor': gpu_args(cq)}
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

class QueueLogger:
    def __init__(self, events, job_id):
        self.events, self.job_id = events, job_id

    def debug(self, msg):
        if msg.startswith('[download] Destination:') or msg.startswith('[download] Downloading item'):
            self.events.put(('log', self.job_id, msg))

    def info(self, msg):
        pass

    def warning(self, msg):
        self.events.put(('log', self.job_id, f'Warning: {msg}'))

    def error(self, msg):
        self.events.put(('log', self.job_id, msg))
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

    def wait_while_paused(self):
        """Holds the download in place while paused; returns as soon as it is resumed or cancelled."""
        while self.paused.is_set() and not self.cancel_current.is_set():
            time.sleep(0.2)

    def run(self):
        while True:
            job = self.jobs.get()
            # Don't start the next job while the session is paused
            while self.paused.is_set() and job['id'] not in self.cancelled_ids:
                time.sleep(0.2)
            if job['id'] in self.cancelled_ids:
                continue
            self.cancel_current.clear()
            self.process(job)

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
            item = f'[{idx}/{count}] ' if idx and count else ''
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
                events.put(('progress', jid, (pct, f'{item}{pct:.0f}%  {speed}  ETA {eta}', name)))
            elif d['status'] == 'finished':
                events.put(('progress', jid, (100, f'{item}Processing...', name)))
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
                if job['gpu_hevc'] and not job['format'].startswith('MP3') and d['postprocessor'] != 'FFmpegExtractAudio':
                    label = label[:-3] + ' (GPU HEVC)...'
                events.put(('status', jid, label))

        events.put(('status', jid, 'Reading video info...'))
        cancelled = False
        try:
            opts = build_options(job, hook, pp_hook, QueueLogger(events, jid))
            with yt_dlp.YoutubeDL(opts) as ydl:
                ret = ydl.download([job['url']])
            events.put(('done', jid, ret))
        except DownloadCancelled:
            cancelled = True
        except Exception as e:  # keep the worker alive whatever happens
            events.put(('log', jid, f'Error: {e}'))
            events.put(('done', jid, 1))

        if cancelled:
            # Clean up outside the 'except' block: the exception keeps yt-dlp's open
            # file handles alive, which would stop Windows from deleting the parts.
            gc.collect()
            if state.get('file'):
                base = glob.escape(state['file'])
                for _attempt in range(20):  # parallel parts may take a moment to close
                    leftovers = glob.glob(base + '.part*') + glob.glob(base + '.ytdl')
                    for leftover in leftovers:
                        try:
                            os.remove(leftover)
                        except OSError:
                            pass
                    if not glob.glob(base + '.part*') and not glob.glob(base + '.ytdl'):
                        break
                    time.sleep(0.5)
            events.put(('cancelled', jid, None))


# ----------------------------------------------------------------- app

class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.settings = load_settings()
        self.title(f'{APP_TITLE} {APP_VERSION}')
        self.geometry('980x640')
        self.minsize(820, 520)
        try:
            self.call('tk', 'scaling', 1.25)
        except tk.TclError:
            pass
        style = ttk.Style(self)
        if 'vista' in style.theme_names():
            style.theme_use('vista')
        style.configure('Big.TButton', padding=(14, 6))

        self.events = queue.Queue()
        self.worker = Downloader(self.events)
        self.worker.start()
        self.jobs = {}
        self.next_id = 1
        self.current_job = None

        nb = ttk.Notebook(self)
        nb.pack(fill='both', expand=True, padx=8, pady=8)
        self.dl_tab = ttk.Frame(nb, padding=10)
        self.lib_tab = ttk.Frame(nb, padding=10)
        nb.add(self.dl_tab, text='  Download  ')
        nb.add(self.lib_tab, text='  Library  ')
        nb.bind('<<NotebookTabChanged>>', lambda e: self.refresh_library() if nb.index('current') == 1 else None)

        self.build_download_tab()
        self.build_library_tab()

        self.status = tk.StringVar(value=f'yt-dlp {yt_dlp.version.__version__}')
        bar = ttk.Frame(self, padding=(10, 0, 10, 6))
        bar.pack(fill='x')
        ttk.Label(bar, textvariable=self.status).pack(side='left')
        # Hidden until a newer stable yt-dlp is found on PyPI
        self.update_btn = ttk.Button(bar, text='Update', style='Big.TButton', command=self.update_ytdlp)
        self.latest_version = None

        self.protocol('WM_DELETE_WINDOW', self.on_close)
        self.after(100, self.poll_events)
        self.after(1500, self.check_for_update)

    # ------------------------------------------------ download tab
    def build_download_tab(self):
        f = self.dl_tab
        f.columnconfigure(1, weight=1)

        ttk.Label(f, text='YouTube link').grid(row=0, column=0, sticky='w')
        self.url_var = tk.StringVar()
        url_entry = ttk.Entry(f, textvariable=self.url_var)
        url_entry.grid(row=0, column=1, sticky='ew', padx=6)
        url_entry.bind('<Return>', lambda e: self.add_job())
        ttk.Button(f, text='Paste', command=self.paste_url).grid(row=0, column=2)

        opts = ttk.Frame(f)
        opts.grid(row=1, column=0, columnspan=3, sticky='ew', pady=10)
        s = self.settings
        self.scope_var = tk.StringVar(value=s['scope'])
        self.tab_var = tk.StringVar(value=s['channel_tab'])
        self.format_var = tk.StringVar(value=s['format'])
        self.quality_var = tk.StringVar(value=s['quality'])
        # Older settings only had an on/off GPU box: map "on" to the visually lossless option
        reenc = s.get('reencode') or ('HEVC GPU - visually lossless' if s.get('gpu_hevc') else REENCODE_OFF)
        self.reencode_var = tk.StringVar(value=reenc if reenc in REENCODE_CHOICES else REENCODE_OFF)
        self.cool_var = tk.BooleanVar(value=s['cooldown'])

        def combo(parent, label, var, values, width, col):
            ttk.Label(parent, text=label).grid(row=0, column=col, sticky='w', padx=(0 if col == 0 else 12, 4))
            c = ttk.Combobox(parent, textvariable=var, values=values, state='readonly', width=width)
            c.grid(row=0, column=col + 1, sticky='w')
            return c

        combo(opts, 'Download', self.scope_var, SCOPES, 13, 0).bind('<<ComboboxSelected>>', self.on_options_changed)
        self.tab_combo = combo(opts, 'Channel section', self.tab_var, list(CHANNEL_TABS), 11, 2)
        combo(opts, 'Format', self.format_var, FORMATS, 19, 4).bind('<<ComboboxSelected>>', self.on_options_changed)
        combo(opts, 'Quality', self.quality_var, QUALITIES, 9, 6)

        opts2 = ttk.Frame(f)
        opts2.grid(row=2, column=0, columnspan=3, sticky='ew')
        ttk.Label(opts2, text='Re-encode').pack(side='left', padx=(0, 4))
        self.gpu_check = ttk.Combobox(opts2, textvariable=self.reencode_var, values=list(REENCODE_CHOICES),
                                      state='readonly', width=34)
        self.gpu_check.pack(side='left')
        ttk.Checkbutton(opts2, variable=self.cool_var,
                        text='Pause 5-15 s between videos (helps avoid YouTube blocks)').pack(side='left', padx=16)
        ttk.Label(opts2, text='Parallel parts').pack(side='left', padx=(8, 4))
        self.parts_var = tk.StringVar(value=s['parallel_parts'] if s['parallel_parts'] in PARALLEL_CHOICES else '4')
        ttk.Combobox(opts2, textvariable=self.parts_var, values=PARALLEL_CHOICES,
                     state='readonly', width=7).pack(side='left')

        subs = ttk.Frame(f)
        subs.grid(row=3, column=0, columnspan=3, sticky='ew', pady=(8, 0))
        self.subs_var = tk.BooleanVar(value=s['subs'])
        self.sub_langs_var = tk.StringVar(value=s['sub_langs'])
        self.auto_subs_var = tk.BooleanVar(value=s['auto_subs'])
        self.embed_subs_var = tk.BooleanVar(value=s['subs_inside'])
        ttk.Checkbutton(subs, text='Subtitles', variable=self.subs_var,
                        command=self.on_options_changed).pack(side='left')
        ttk.Label(subs, text='Languages').pack(side='left', padx=(10, 4))
        self.sub_entry = ttk.Entry(subs, textvariable=self.sub_langs_var, width=18)
        self.sub_entry.pack(side='left')
        self.sub_pick_btn = ttk.Button(subs, text='Choose...', command=self.pick_subtitles)
        self.sub_pick_btn.pack(side='left', padx=(6, 0))
        self.auto_subs_check = ttk.Checkbutton(subs, text='Include auto-generated', variable=self.auto_subs_var)
        self.auto_subs_check.pack(side='left', padx=(12, 0))
        self.embed_subs_check = ttk.Checkbutton(subs, text='Inside the video (no .srt files)', variable=self.embed_subs_var)
        self.embed_subs_check.pack(side='left', padx=(12, 0))
        ttk.Label(subs, text='(e.g. en, vi, ja)', foreground='gray').pack(side='left', padx=(12, 0))

        folder = ttk.Frame(f)
        folder.grid(row=4, column=0, columnspan=3, sticky='ew', pady=10)
        folder.columnconfigure(1, weight=1)
        ttk.Label(folder, text='Save to').grid(row=0, column=0, sticky='w')
        self.dir_var = tk.StringVar(value=s['download_dir'])
        ttk.Entry(folder, textvariable=self.dir_var, state='readonly').grid(row=0, column=1, sticky='ew', padx=6)
        ttk.Button(folder, text='Change...', command=self.choose_dir).grid(row=0, column=2)
        ttk.Button(folder, text='Open', command=lambda: os.startfile(self.dir_var.get())).grid(row=0, column=3, padx=(6, 0))

        btns = ttk.Frame(f)
        btns.grid(row=5, column=0, columnspan=3, sticky='w')
        ttk.Button(btns, text='Add to queue', style='Big.TButton', command=self.add_job).pack(side='left')
        self.pause_btn = ttk.Button(btns, text='⏸ Pause', style='Big.TButton', command=self.toggle_pause)
        self.pause_btn.pack(side='left', padx=(8, 0))
        ttk.Button(btns, text='⏹ Stop all', style='Big.TButton', command=self.stop_all).pack(side='left', padx=(8, 0))
        ttk.Button(btns, text='Cancel selected', command=self.cancel_selected).pack(side='left', padx=(16, 0))
        ttk.Button(btns, text='Clear finished', command=self.clear_finished).pack(side='left', padx=(8, 0))

        cols = ('status', 'progress', 'details')
        self.queue_view = ttk.Treeview(f, columns=cols, height=7)
        self.queue_view.heading('#0', text='Link')
        self.queue_view.heading('status', text='Status')
        self.queue_view.heading('progress', text='Progress')
        self.queue_view.heading('details', text='Current file')
        self.queue_view.column('#0', width=300)
        self.queue_view.column('status', width=110, stretch=False)
        self.queue_view.column('progress', width=200, stretch=False)
        self.queue_view.column('details', width=260)
        self.queue_view.grid(row=6, column=0, columnspan=3, sticky='nsew', pady=(10, 6))
        f.rowconfigure(6, weight=2)

        self.progress = ttk.Progressbar(f, maximum=100)
        self.progress.grid(row=7, column=0, columnspan=3, sticky='ew')

        log_frame = ttk.Frame(f)
        log_frame.grid(row=8, column=0, columnspan=3, sticky='nsew', pady=(6, 0))
        f.rowconfigure(8, weight=1)
        self.log = tk.Text(log_frame, height=6, wrap='word', state='disabled', font=('Consolas', 9))
        sb = ttk.Scrollbar(log_frame, command=self.log.yview)
        self.log.configure(yscrollcommand=sb.set)
        self.log.pack(side='left', fill='both', expand=True)
        sb.pack(side='right', fill='y')

        self.on_options_changed()

    def on_options_changed(self, _event=None):
        self.tab_combo.configure(state='readonly' if self.scope_var.get() == 'Channel' else 'disabled')
        is_mp4 = not self.format_var.get().startswith('MP3')  # MP4 or MKV
        self.gpu_check.configure(state='readonly' if is_mp4 else 'disabled')
        subs_on = self.subs_var.get()
        for w in (self.sub_entry, self.sub_pick_btn, self.auto_subs_check):
            w.configure(state='normal' if subs_on else 'disabled')
        self.embed_subs_check.configure(state='normal' if subs_on and is_mp4 else 'disabled')

    # ------------------------------------------------ pause / stop
    def toggle_pause(self):
        if self.worker.paused.is_set():
            self.worker.paused.clear()
            self.pause_btn.configure(text='⏸ Pause')
            self.write_log('Resumed.')
            if self.current_job is not None and self.queue_view.exists(str(self.current_job)):
                self.queue_view.set(str(self.current_job), 'status', 'Working')
        else:
            self.worker.paused.set()
            self.pause_btn.configure(text='▶ Resume')
            self.write_log('Paused. Press Resume to continue where it stopped.')

    def stop_all(self):
        pending = [iid for iid in self.queue_view.get_children()
                   if self.queue_view.set(iid, 'status') not in ('Done', 'Failed', 'Cancelled', 'Some failed')]
        if not pending:
            return
        if not messagebox.askyesno(APP_TITLE, f'Stop the current download and cancel all {len(pending)} queued job(s)?'):
            return
        for iid in pending:
            jid = int(iid)
            if jid == self.current_job:
                self.worker.cancel_current.set()
                self.queue_view.set(iid, 'status', 'Cancelling...')
            else:
                self.worker.cancelled_ids.add(jid)
                self.queue_view.set(iid, 'status', 'Cancelled')
        # Un-pause so the worker can notice the cancellation and stay ready for new jobs
        self.worker.paused.clear()
        self.pause_btn.configure(text='⏸ Pause')
        self.write_log('Stopped all downloads.')

    # ------------------------------------------------ subtitles
    def pick_subtitles(self):
        url = self.url_var.get().strip()
        if not url.startswith(('http://', 'https://')):
            messagebox.showinfo(APP_TITLE, 'Paste the YouTube link first, then press Choose... to see its subtitles.')
            return
        self.sub_pick_btn.configure(state='disabled', text='Looking...')

        def work():
            try:
                found, err = list_subtitles(url), None
            except Exception as e:
                found, err = [], str(e)
            self.after(0, lambda: self.show_subtitle_picker(found, err))

        threading.Thread(target=work, daemon=True).start()

    def show_subtitle_picker(self, found, err):
        self.sub_pick_btn.configure(state='normal', text='Choose...')
        if err:
            messagebox.showerror(APP_TITLE, f'Could not read subtitles:\n{err[-400:]}')
            return
        if not found:
            messagebox.showinfo(APP_TITLE, 'This video has no subtitles.')
            return
        win = tk.Toplevel(self)
        win.title('Choose subtitles')
        win.transient(self)
        win.geometry('460x460')
        ttk.Label(win, text='Select one or more (Ctrl+click). For playlists and channels,\n'
                            'this list comes from the first video.').pack(padx=12, pady=(10, 6), anchor='w')
        frame = ttk.Frame(win)
        frame.pack(fill='both', expand=True, padx=12)
        lb = tk.Listbox(frame, selectmode='extended', activestyle='none')
        sb = ttk.Scrollbar(frame, command=lb.yview)
        lb.configure(yscrollcommand=sb.set)
        lb.pack(side='left', fill='both', expand=True)
        sb.pack(side='right', fill='y')
        current = {l.strip() for l in self.sub_langs_var.get().split(',') if l.strip()}
        for i, (code, label, _auto) in enumerate(found):
            lb.insert('end', label)
            if code in current:
                lb.selection_set(i)

        def ok():
            picked = [found[i] for i in lb.curselection()]
            if picked:
                codes = list(dict.fromkeys(code for code, _l, _a in picked))
                self.sub_langs_var.set(', '.join(codes))
                self.subs_var.set(True)
                if any(a for _c, _l, a in picked):
                    self.auto_subs_var.set(True)
                self.on_options_changed()
            win.destroy()

        btns = ttk.Frame(win)
        btns.pack(pady=10)
        ttk.Button(btns, text='Use selected', command=ok).pack(side='left', padx=4)
        ttk.Button(btns, text='Cancel', command=win.destroy).pack(side='left', padx=4)
        win.grab_set()

    def paste_url(self):
        try:
            self.url_var.set(self.clipboard_get().strip())
        except tk.TclError:
            pass

    def choose_dir(self):
        d = filedialog.askdirectory(initialdir=self.dir_var.get(), title='Choose download folder')
        if d:
            self.dir_var.set(os.path.normpath(d))
            self.persist()
            self.lib_root_var.set(self.dir_var.get())

    def persist(self):
        self.settings.update({
            'download_dir': self.dir_var.get(), 'scope': self.scope_var.get(),
            'channel_tab': self.tab_var.get(), 'format': self.format_var.get(),
            'quality': self.quality_var.get(), 'reencode': self.reencode_var.get(),
            'cooldown': self.cool_var.get(), 'subs': self.subs_var.get(),
            'sub_langs': self.sub_langs_var.get(), 'auto_subs': self.auto_subs_var.get(),
            'subs_inside': self.embed_subs_var.get(), 'parallel_parts': self.parts_var.get(),
        })
        save_settings(self.settings)

    def write_log(self, text):
        self.log.configure(state='normal')
        self.log.insert('end', time.strftime('%H:%M:%S  ') + text + '\n')
        self.log.see('end')
        self.log.configure(state='disabled')

    def add_job(self):
        url = self.url_var.get().strip()
        if not url.startswith(('http://', 'https://')):
            messagebox.showwarning(APP_TITLE, 'Please enter a full YouTube link (starting with https://).')
            return
        if not os.path.isdir(self.dir_var.get()):
            messagebox.showwarning(APP_TITLE, 'The download folder does not exist. Please choose another one.')
            return
        scope = self.scope_var.get()
        if scope == 'Channel':
            url = normalise_channel_url(url, self.tab_var.get())
        job = {
            'id': self.next_id, 'url': url, 'scope': scope, 'format': self.format_var.get(),
            'quality': self.quality_var.get(), 'reencode': self.reencode_var.get(),
            'gpu_hevc': bool(REENCODE_CHOICES.get(self.reencode_var.get())),
            'cooldown': self.cool_var.get(), 'download_dir': self.dir_var.get(), 'failed': 0,
            'subs': self.subs_var.get(), 'sub_langs': self.sub_langs_var.get(),
            'auto_subs': self.auto_subs_var.get(), 'subs_inside': self.embed_subs_var.get(),
            'parallel_parts': self.parts_var.get(),
        }
        self.next_id += 1
        self.jobs[job['id']] = job
        fmt = job['format'].split()[0]
        self.queue_view.insert('', 'end', iid=str(job['id']), text=url,
                               values=('Waiting', f'{scope}, {fmt}, {job["quality"]}', ''))
        self.worker.jobs.put(job)
        self.url_var.set('')
        self.persist()
        self.write_log(f'Queued: {url}')

    def cancel_selected(self):
        for iid in self.queue_view.selection():
            jid = int(iid)
            status = self.queue_view.set(iid, 'status')
            if status in ('Done', 'Failed', 'Cancelled', 'Some failed'):
                continue
            if jid == self.current_job:
                self.worker.cancel_current.set()
                self.queue_view.set(iid, 'status', 'Cancelling...')
            else:
                self.worker.cancelled_ids.add(jid)
                self.queue_view.set(iid, 'status', 'Cancelled')

    def clear_finished(self):
        for iid in self.queue_view.get_children():
            if self.queue_view.set(iid, 'status') in ('Done', 'Failed', 'Cancelled', 'Some failed'):
                self.queue_view.delete(iid)

    def poll_events(self):
        try:
            while True:
                kind, jid, data = self.events.get_nowait()
                iid = str(jid)
                exists = self.queue_view.exists(iid)
                if kind in ('status', 'progress') and self.current_job != jid:
                    self.current_job = jid
                    if exists:
                        self.queue_view.set(iid, 'status', 'Working')
                if kind == 'status' and exists:
                    self.queue_view.set(iid, 'progress', data)
                elif kind == 'progress':
                    pct, text, name = data
                    self.progress['value'] = pct
                    if exists:
                        self.queue_view.set(iid, 'progress', text)
                        self.queue_view.set(iid, 'details', name)
                elif kind == 'paused' and exists:
                    self.queue_view.set(iid, 'status', 'Paused')
                elif kind == 'resumed' and exists:
                    self.queue_view.set(iid, 'status', 'Working')
                elif kind == 'log':
                    self.write_log(data)
                elif kind == 'failed_item':
                    self.jobs[jid]['failed'] += 1
                elif kind in ('done', 'cancelled'):
                    self.current_job = None
                    self.progress['value'] = 0
                    if kind == 'cancelled':
                        label, msg = 'Cancelled', 'Cancelled.'
                    elif data == 0:
                        label, msg = 'Done', 'Finished.'
                    elif self.jobs[jid]['failed'] and self.jobs[jid]['scope'] != 'Single video':
                        label, msg = 'Some failed', f'Finished, but {self.jobs[jid]["failed"]} item(s) failed or were skipped.'
                    else:
                        label, msg = 'Failed', 'Failed. See the messages above.'
                    if exists:
                        self.queue_view.set(iid, 'status', label)
                        self.queue_view.set(iid, 'progress', '')
                    self.write_log(f'{msg} ({self.jobs[jid]["url"]})')
                    self.status.set(f'yt-dlp {yt_dlp.version.__version__}  |  Last job: {label}')
        except queue.Empty:
            pass
        self.after(100, self.poll_events)

    # ------------------------------------------------ library tab
    def build_library_tab(self):
        f = self.lib_tab
        f.columnconfigure(1, weight=1)
        f.rowconfigure(2, weight=1)

        ttk.Label(f, text='Folder').grid(row=0, column=0, sticky='w')
        self.lib_root_var = tk.StringVar(value=self.settings['download_dir'])
        ttk.Entry(f, textvariable=self.lib_root_var, state='readonly').grid(row=0, column=1, sticky='ew', padx=6)
        ttk.Button(f, text='Browse...', command=self.choose_lib_root).grid(row=0, column=2)
        ttk.Button(f, text='Refresh', command=self.refresh_library).grid(row=0, column=3, padx=(6, 0))

        bar = ttk.Frame(f)
        bar.grid(row=1, column=0, columnspan=4, sticky='ew', pady=8)
        ttk.Label(bar, text='Search').pack(side='left')
        self.search_var = tk.StringVar()
        se = ttk.Entry(bar, textvariable=self.search_var, width=28)
        se.pack(side='left', padx=6)
        se.bind('<KeyRelease>', lambda e: self.schedule_search())
        for text, cmd in (('Open', self.lib_open), ('Show in Explorer', self.lib_reveal),
                          ('Rename', self.lib_rename), ('Move to...', self.lib_move),
                          ('New folder', self.lib_new_folder), ('Delete', self.lib_delete)):
            ttk.Button(bar, text=text, command=cmd).pack(side='left', padx=(6, 0))

        cols = ('size', 'modified', 'type')
        tree_frame = ttk.Frame(f)
        tree_frame.grid(row=2, column=0, columnspan=4, sticky='nsew')
        self.lib = ttk.Treeview(tree_frame, columns=cols, selectmode='extended')
        self.lib.heading('#0', text='Name', command=lambda: self.sort_library('name'))
        self.lib.heading('size', text='Size', command=lambda: self.sort_library('size'))
        self.lib.heading('modified', text='Modified', command=lambda: self.sort_library('modified'))
        self.lib.heading('type', text='Type')
        self.lib.column('#0', width=460)
        self.lib.column('size', width=90, anchor='e', stretch=False)
        self.lib.column('modified', width=140, stretch=False)
        self.lib.column('type', width=80, stretch=False)
        sb = ttk.Scrollbar(tree_frame, command=self.lib.yview)
        self.lib.configure(yscrollcommand=sb.set)
        self.lib.pack(side='left', fill='both', expand=True)
        sb.pack(side='right', fill='y')
        self.lib.bind('<<TreeviewOpen>>', self.on_lib_open)
        self.lib.bind('<Double-1>', self.on_lib_double)
        self.lib.bind('<Delete>', lambda e: self.lib_delete())
        self.lib.bind('<F2>', lambda e: self.lib_rename())

        self.lib_summary = tk.StringVar()
        ttk.Label(f, textvariable=self.lib_summary).grid(row=3, column=0, columnspan=4, sticky='w', pady=(6, 0))
        self.lib_sort = ('name', False)
        self._search_after = None

    def choose_lib_root(self):
        d = filedialog.askdirectory(initialdir=self.lib_root_var.get(), title='Choose a folder to manage')
        if d:
            self.lib_root_var.set(os.path.normpath(d))
            self.refresh_library()

    def entries(self, folder):
        rows = []
        try:
            with os.scandir(folder) as it:
                for e in it:
                    try:
                        st = e.stat()
                        is_dir = e.is_dir()
                    except OSError:
                        continue
                    if e.name.startswith('.') or e.name.lower() in ('desktop.ini', 'thumbs.db'):
                        continue
                    rows.append({'path': e.path, 'name': e.name, 'dir': is_dir,
                                 'size': folder_size(e.path) if is_dir else st.st_size,
                                 'modified': st.st_mtime})
        except OSError:
            pass
        key, rev = self.lib_sort
        rows.sort(key=lambda r: (not r['dir'], r[key] if key != 'name' else r['name'].lower()),
                  reverse=False)
        if rev:
            dirs = [r for r in rows if r['dir']][::-1]
            files = [r for r in rows if not r['dir']][::-1]
            rows = dirs + files
        return rows

    def insert_row(self, parent, r, label=None):
        ext = os.path.splitext(r['name'])[1].lstrip('.').upper()
        iid = self.lib.insert(parent, 'end', iid=r['path'], text=label or r['name'],
                              values=(human_size(r['size']),
                                      time.strftime('%Y-%m-%d %H:%M', time.localtime(r['modified'])),
                                      'Folder' if r['dir'] else ext))
        if r['dir']:
            self.lib.insert(iid, 'end', iid=r['path'] + '|dummy', text='')

    def refresh_library(self):
        root = self.lib_root_var.get()
        opened = {i for i in self._all_items() if self.lib.item(i, 'open')}
        self.lib.delete(*self.lib.get_children())
        if self.search_var.get().strip():
            self.run_search()
            return
        rows = self.entries(root)
        for r in rows:
            self.insert_row('', r)
        for path in sorted(opened, key=len):
            if self.lib.exists(path):
                self.lib.item(path, open=True)
                self.populate(path)
        total = sum(r['size'] for r in rows)
        self.lib_summary.set(f'{len(rows)} items  |  {human_size(total)} in this folder'
                             '  |  Tip: double-click to open, F2 to rename, Delete to move to Recycle Bin')

    def _all_items(self, parent=''):
        for i in self.lib.get_children(parent):
            yield i
            yield from self._all_items(i)

    def populate(self, iid):
        kids = self.lib.get_children(iid)
        if len(kids) == 1 and kids[0].endswith('|dummy'):
            self.lib.delete(kids[0])
            for r in self.entries(iid):
                self.insert_row(iid, r)

    def on_lib_open(self, _event):
        iid = self.lib.focus()
        if iid:
            self.populate(iid)

    def on_lib_double(self, event):
        iid = self.lib.identify_row(event.y)
        if iid and os.path.isfile(iid):
            os.startfile(iid)

    def sort_library(self, key):
        cur_key, rev = self.lib_sort
        self.lib_sort = (key, not rev if key == cur_key else key != 'name')
        self.refresh_library()

    def schedule_search(self):
        if self._search_after:
            self.after_cancel(self._search_after)
        self._search_after = self.after(300, self.refresh_library)

    def run_search(self):
        term = self.search_var.get().strip().lower()
        root = self.lib_root_var.get()
        count = 0
        for folder, dirs, files in os.walk(root):
            for name in dirs + files:
                if term in name.lower():
                    path = os.path.join(folder, name)
                    try:
                        st = os.stat(path)
                    except OSError:
                        continue
                    is_dir = os.path.isdir(path)
                    self.insert_row('', {'path': path, 'name': name, 'dir': is_dir,
                                         'size': folder_size(path) if is_dir else st.st_size,
                                         'modified': st.st_mtime},
                                    label=os.path.relpath(path, root))
                    count += 1
                    if count >= 500:
                        self.lib_summary.set('Showing the first 500 matches.')
                        return
        self.lib_summary.set(f'{count} matches for "{term}"')

    def selected_paths(self):
        return [i for i in self.lib.selection() if not i.endswith('|dummy')]

    def lib_open(self):
        for p in self.selected_paths()[:5]:
            os.startfile(p)

    def lib_reveal(self):
        paths = self.selected_paths()
        target = paths[0] if paths else self.lib_root_var.get()
        subprocess.run(['explorer', '/select,', os.path.normpath(target)])

    def lib_rename(self):
        paths = self.selected_paths()
        if len(paths) != 1:
            messagebox.showinfo(APP_TITLE, 'Select one item to rename.')
            return
        old = paths[0]
        new_name = simple_input(self, 'Rename', 'New name:', os.path.basename(old))
        if not new_name or new_name == os.path.basename(old):
            return
        if any(c in new_name for c in '\\/:*?"<>|'):
            messagebox.showwarning(APP_TITLE, 'A name cannot contain any of these characters: \\ / : * ? " < > |')
            return
        new = os.path.join(os.path.dirname(old), new_name)
        if os.path.exists(new):
            messagebox.showwarning(APP_TITLE, 'Something with that name already exists here.')
            return
        try:
            os.rename(old, new)
        except OSError as e:
            messagebox.showerror(APP_TITLE, f'Could not rename:\n{e}')
        self.refresh_library()

    def lib_move(self):
        paths = self.selected_paths()
        if not paths:
            messagebox.showinfo(APP_TITLE, 'Select what you want to move first.')
            return
        dest = filedialog.askdirectory(initialdir=self.lib_root_var.get(), title='Move to folder')
        if not dest:
            return
        errors = []
        for p in paths:
            target = os.path.join(dest, os.path.basename(p))
            if os.path.exists(target):
                errors.append(f'{os.path.basename(p)}: already exists in the destination')
                continue
            try:
                shutil.move(p, target)
            except OSError as e:
                errors.append(f'{os.path.basename(p)}: {e}')
        if errors:
            messagebox.showwarning(APP_TITLE, 'Some items were not moved:\n\n' + '\n'.join(errors[:10]))
        self.refresh_library()

    def lib_new_folder(self):
        paths = self.selected_paths()
        parent = self.lib_root_var.get()
        if paths:
            parent = paths[0] if os.path.isdir(paths[0]) else os.path.dirname(paths[0])
        name = simple_input(self, 'New folder', f'Create a folder inside\n{parent}', 'New folder')
        if not name:
            return
        try:
            os.makedirs(os.path.join(parent, name), exist_ok=False)
        except OSError as e:
            messagebox.showerror(APP_TITLE, f'Could not create folder:\n{e}')
        self.refresh_library()

    def lib_delete(self):
        paths = self.selected_paths()
        if not paths:
            return
        names = '\n'.join(os.path.basename(p) for p in paths[:8]) + ('\n...' if len(paths) > 8 else '')
        where = 'to the Recycle Bin' if send2trash else 'PERMANENTLY'
        if not messagebox.askyesno(APP_TITLE, f'Move {len(paths)} item(s) {where}?\n\n{names}'):
            return
        for p in paths:
            try:
                if send2trash:
                    send2trash(p)
                elif os.path.isdir(p):
                    shutil.rmtree(p)
                else:
                    os.remove(p)
            except OSError as e:
                messagebox.showerror(APP_TITLE, f'Could not delete {os.path.basename(p)}:\n{e}')
        self.refresh_library()

    # ------------------------------------------------ yt-dlp updates
    def check_for_update(self):
        """Ask PyPI for the latest stable yt-dlp in the background; show the Update button if newer."""
        def work():
            latest = fetch_latest_ytdlp()
            self.after(0, lambda: self.on_update_checked(latest))
        threading.Thread(target=work, daemon=True).start()
        self.after(6 * 60 * 60 * 1000, self.check_for_update)  # check again every 6 hours

    def on_update_checked(self, latest):
        current = yt_dlp.version.__version__
        if latest and version_tuple(latest) > version_tuple(current):
            self.latest_version = latest
            self.update_btn.configure(text=f'Update yt-dlp to {latest}')
            self.update_btn.pack(side='right')
            self.status.set(f'yt-dlp {current}  |  A newer version ({latest}) is available')
        else:
            self.update_btn.pack_forget()

    def update_ytdlp(self):
        if self.current_job is not None or not self.worker.jobs.empty():
            messagebox.showinfo(APP_TITLE, 'Please wait until the downloads finish, then press Update again.')
            return
        self.update_btn.configure(state='disabled', text='Updating...')
        self.status.set('Updating yt-dlp, please wait...')
        python = sys.executable.replace('pythonw.exe', 'python.exe')
        no_window = getattr(subprocess, 'CREATE_NO_WINDOW', 0)

        def work():
            r = subprocess.run([python, '-m', 'pip', 'install', '--upgrade', 'yt-dlp[default,curl-cffi]',
                                '--quiet', '--disable-pip-version-check'],
                               capture_output=True, text=True, creationflags=no_window)
            self.after(0, lambda: self.on_updated(r.returncode == 0, r.stderr))

        threading.Thread(target=work, daemon=True).start()

    def on_updated(self, ok, err):
        self.update_btn.configure(state='normal')
        if not ok:
            self.update_btn.configure(text='Retry update')
            self.status.set('Update failed')
            messagebox.showerror(APP_TITLE, f'The update failed:\n\n{err[-600:]}')
            return
        self.update_btn.pack_forget()
        self.persist()
        messagebox.showinfo(APP_TITLE, 'yt-dlp was updated. The app will now restart to use it.')
        subprocess.Popen([sys.executable, os.path.abspath(__file__)], cwd=APP_DIR)
        self.destroy()

    def on_close(self):
        if self.current_job is not None or not self.worker.jobs.empty():
            if not messagebox.askyesno(APP_TITLE, 'Downloads are still running. Quit anyway?'):
                return
        self.persist()
        self.destroy()


def simple_input(parent, title, prompt, initial=''):
    win = tk.Toplevel(parent)
    win.title(title)
    win.transient(parent)
    win.resizable(False, False)
    ttk.Label(win, text=prompt).pack(padx=14, pady=(12, 4), anchor='w')
    var = tk.StringVar(value=initial)
    e = ttk.Entry(win, textvariable=var, width=50)
    e.pack(padx=14, fill='x')
    e.select_range(0, len(os.path.splitext(initial)[0]) or 'end')
    e.focus_set()
    result = {'value': None}

    def ok(_=None):
        result['value'] = var.get().strip()
        win.destroy()

    btns = ttk.Frame(win)
    btns.pack(pady=12)
    ttk.Button(btns, text='OK', command=ok).pack(side='left', padx=4)
    ttk.Button(btns, text='Cancel', command=win.destroy).pack(side='left', padx=4)
    win.bind('<Return>', ok)
    win.bind('<Escape>', lambda e: win.destroy())
    win.grab_set()
    parent.wait_window(win)
    return result['value']


if __name__ == '__main__':
    App().mainloop()
