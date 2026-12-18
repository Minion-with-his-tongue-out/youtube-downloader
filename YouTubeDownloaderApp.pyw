"""YouTube Downloader 4 - modern desktop app.

The window is an HTML page (ui/index.html) shown with pywebview (Microsoft Edge WebView2);
all downloading and file work happens in Python (engine.py) and is called from the page
through the Api class below. The previous plain window is kept as YouTubeDownloaderApp_classic.pyw.
"""
import ctypes
import json
import os
import queue
import shutil
import subprocess
import sys
import threading
import time

import webview

import engine
from engine import (APP_DIR, APP_TITLE, APP_VERSION, CHANNEL_TABS, FORMATS, PARALLEL_CHOICES, QUALITIES,
                    REENCODE_CHOICES, REENCODE_OFF, SCOPES, Downloader, check_updates, fetch_latest_ytdlp,
                    folder_size, list_subtitles, load_settings, scan_entries, normalise_channel_url, save_settings,
                    version_tuple)

try:
    from send2trash import send2trash
except ImportError:
    send2trash = None

NO_WINDOW = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
VIDEO_EXT = {'.mp4', '.mkv', '.webm', '.mov', '.avi', '.m4v'}
AUDIO_EXT = {'.mp3', '.m4a', '.opus', '.flac', '.wav', '.aac', '.ogg'}


def entry_info(path, with_size=True):
    st = os.stat(path)
    is_dir = os.path.isdir(path)
    ext = os.path.splitext(path)[1].lower()
    kind = 'folder' if is_dir else 'video' if ext in VIDEO_EXT else 'audio' if ext in AUDIO_EXT else 'file'
    return {'path': path, 'name': os.path.basename(path), 'kind': kind, 'ext': ext.lstrip('.').upper(),
            'size': (folder_size(path) if is_dir else st.st_size) if with_size else None,
            'modified': st.st_mtime}


class Api:
    """Every public method here can be called from the page as `await pywebview.api.<name>(...)`."""

    def __init__(self):
        self._window = None
        self._settings = load_settings()
        self._events = queue.Queue()
        self._worker = Downloader(self._events)
        self._worker.start()
        self._jobs = {}
        self._scans = {}
        self._next_id = 1
        self._current_job = None
        self._lock = threading.Lock()
        threading.Thread(target=self._pump, daemon=True).start()

    # ----------------------------------------------------------- start-up
    def init(self):
        s = self._settings
        if str(s.get('reencode') or '').startswith('Off'):
            s['reencode'] = REENCODE_OFF  # older label for the same choice
        if not s.get('reencode') or s['reencode'] not in REENCODE_CHOICES:
            s['reencode'] = 'HEVC GPU - visually lossless' if s.get('gpu_hevc') else REENCODE_OFF
        update_result = None
        result_file = os.path.join(APP_DIR, 'update_result.txt')
        if os.path.exists(result_file):
            with open(result_file, encoding='utf-8') as f:
                lines = f.read().split('\n', 2)
            update_result = {'ok': lines[0] == 'ok', 'version': lines[1] if len(lines) > 1 else '',
                             'error': lines[2] if len(lines) > 2 else ''}
            os.remove(result_file)
        return {
            'settings': s, 'version': APP_VERSION, 'ytdlp': engine.yt_dlp.version.__version__,
            'choices': {'scopes': SCOPES, 'tabs': list(CHANNEL_TABS), 'formats': FORMATS, 'qualities': QUALITIES,
                        'reencode': list(REENCODE_CHOICES), 'parallel': PARALLEL_CHOICES},
            'update_result': update_result,
        }

    def save_settings(self, values):
        self._settings.update(values)
        save_settings(self._settings)
        return True

    # ----------------------------------------------------------- downloads
    def add_job(self, opts):
        url = (opts.get('url') or '').strip()
        if not url.startswith(('http://', 'https://')):
            return {'error': 'Please paste a full YouTube link (starting with https://).'}
        if not os.path.isdir(opts.get('download_dir', '')):
            return {'error': 'The save folder does not exist. Please choose another one.'}
        if opts['scope'] == 'Channel':
            url = normalise_channel_url(url, opts.get('channel_tab', 'Everything'))
        with self._lock:
            jid = self._next_id
            self._next_id += 1
        scan = self._scans.get(opts.pop('scan_key', None))
        skip = opts.pop('skip', None)
        job = dict(opts, id=jid, url=url, failed=0,
                   gpu_hevc=bool(REENCODE_CHOICES.get(opts.get('reencode'))))
        if scan is not None:
            job['scan'] = scan
            job['skip_ids'] = set(skip or [])
        self._jobs[jid] = job
        self._worker.jobs.put(job)
        self.save_settings({k: v for k, v in opts.items() if k != 'url'})
        out = {'id': jid, 'url': url, 'scope': job['scope'], 'format': job['format'].split()[0],
               'quality': job['quality']}
        if scan is not None:
            out.update(title=scan['title'] or url, total=len(scan['entries']), skipped=len(job['skip_ids']))
        return out

    def scan(self, url, scope, channel_tab):
        """List a playlist's or channel's videos so the user can untick the ones to skip."""
        url = (url or '').strip()
        if not url.startswith(('http://', 'https://')):
            return {'error': 'Please paste a full YouTube link (starting with https://).'}
        if scope == 'Channel':
            url = normalise_channel_url(url, channel_tab or 'Everything')
        try:
            res = scan_entries(url)
        except Exception as e:
            return {'error': str(e)[-400:]}
        with self._lock:
            key = f'scan{self._next_id}-{len(self._scans)}'
            self._scans[key] = res
        return dict(res, key=key)

    def job_entries(self, jid):
        job = self._jobs.get(int(jid))
        if not job or 'scan' not in job:
            return {'error': 'This download has no video list.'}
        return dict(job['scan'], skip=sorted(job['skip_ids']))

    def set_skip(self, jid, ids):
        job = self._jobs.get(int(jid))
        if not job or 'skip_ids' not in job:
            return {'error': 'This download has no video list.'}
        job['skip_ids'].clear()            # same set object the downloader is reading
        job['skip_ids'].update(ids)
        return {'skipped': len(job['skip_ids'])}

    def skip_failed(self, jid, keys):
        """Give up on failed videos for good: delete the pieces they left behind."""
        for k in keys:
            self._worker.discard_failure(int(jid), k)
        return True

    def retry_failed(self, jid, keys):
        """Queue failed videos again as a new download; it resumes from the pieces already saved."""
        orig = self._jobs.get(int(jid))
        if not orig or not keys:
            return {'error': 'That download is no longer in the queue.'}
        with self._lock:
            new = self._next_id
            self._next_id += 1
        job = dict(orig, id=new, failed=0)
        out = {'id': new, 'url': orig['url'], 'scope': orig['scope'], 'format': orig['format'].split()[0],
               'quality': orig['quality']}
        if 'scan' in orig:
            entries = [e for e in orig['scan']['entries'] if e['id'] in keys]
            job['scan'] = dict(orig['scan'], entries=entries)
            job['skip_ids'] = set()
            first = entries[0]['title'] if entries else ''
            out.update(title=('Retry: ' + first) if len(entries) == 1 else f'Retry: {len(entries)} videos from {orig["scan"].get("title") or "the playlist"}',
                       total=len(entries), skipped=0)
        else:
            out['title'] = 'Retry: ' + (orig.get('title') or orig['url'])
        for k in keys:
            self._worker.keep_failure(int(jid), k)
        self._jobs[new] = job
        self._worker.jobs.put(job)
        return out

    def set_paused(self, paused):
        (self._worker.paused.set if paused else self._worker.paused.clear)()
        return paused

    def cancel(self, jid):
        jid = int(jid)
        for (j, k) in list(self._worker.failures):
            if j == jid:
                self._worker.discard_failure(j, k)
        return self._worker.cancel(jid)

    def stop_all(self, ids):
        for jid in ids:
            self.cancel(jid)
        self._worker.paused.clear()
        return True

    def busy(self):
        return self._worker.busy()

    def list_subs(self, url):
        try:
            return {'subs': [{'code': c, 'label': l, 'auto': a} for c, l, a in list_subtitles(url)]}
        except Exception as e:
            return {'error': str(e)[-400:]}

    def _pump(self):
        """Forwards download events to the page (batched to keep the page smooth)."""
        while True:
            batch = [self._events.get()]
            time.sleep(0.15)
            while not self._events.empty():
                batch.append(self._events.get_nowait())
            out = []
            for kind, jid, data in batch:
                if kind in ('status', 'progress'):
                    self._current_job = jid
                elif kind == 'failed_item':
                    self._jobs[jid]['failed'] += 1
                    continue
                elif kind in ('done', 'cancelled'):
                    self._current_job = None
                    job = self._jobs.get(jid, {})
                    if kind == 'cancelled':
                        data = {'result': 'cancelled'}
                    elif data == 0:
                        data = {'result': 'done'}
                    elif job.get('failed') and job.get('scope') != 'Single video':
                        data = {'result': 'partial', 'failed': job['failed']}
                    else:
                        data = {'result': 'failed'}
                    kind = 'finished'
                out.append({'kind': kind, 'id': jid, 'data': data})
            if self._window and out:
                try:
                    self._window.evaluate_js(f'window.onEngine({json.dumps(out)})')
                except Exception:
                    pass

    def get_clipboard(self):
        """Text on the Windows clipboard (read in Python so the page needs no clipboard permission)."""
        import ctypes
        u, k = ctypes.windll.user32, ctypes.windll.kernel32
        u.GetClipboardData.restype = ctypes.c_void_p
        k.GlobalLock.argtypes = [ctypes.c_void_p]
        k.GlobalLock.restype = ctypes.c_wchar_p
        k.GlobalUnlock.argtypes = [ctypes.c_void_p]
        if not u.OpenClipboard(None):
            return ''
        try:
            h = u.GetClipboardData(13)  # CF_UNICODETEXT
            if not h:
                return ''
            text = k.GlobalLock(h) or ''
            k.GlobalUnlock(h)
            return text.strip()
        finally:
            u.CloseClipboard()

    # ----------------------------------------------------------- files & folders
    def choose_folder(self, initial=''):
        res = self._window.create_file_dialog(webview.FOLDER_DIALOG, directory=initial or APP_DIR)
        return os.path.normpath(res[0]) if res else None

    def open_path(self, path):
        if os.path.exists(path):
            os.startfile(path)
        return True

    def reveal(self, path):
        subprocess.run(['explorer', '/select,', os.path.normpath(path)])
        return True

    def lib_list(self, folder):
        if not os.path.isdir(folder):
            return {'error': 'Folder not found.'}
        items = []
        try:
            with os.scandir(folder) as it:
                for e in it:
                    if e.name.startswith('.') or e.name.lower() in ('desktop.ini', 'thumbs.db'):
                        continue
                    try:
                        items.append(entry_info(e.path))
                    except OSError:
                        pass
        except OSError as e:
            return {'error': str(e)}
        return {'folder': folder, 'parent': os.path.dirname(folder) if os.path.dirname(folder) != folder else None,
                'items': items}

    def lib_search(self, root, term):
        term = term.lower().strip()
        found = []
        for folder, dirs, files in os.walk(root):
            for name in dirs + files:
                if term in name.lower():
                    try:
                        info = entry_info(os.path.join(folder, name))
                        info['name'] = os.path.relpath(info['path'], root)
                        found.append(info)
                    except OSError:
                        pass
                    if len(found) >= 500:
                        return {'items': found, 'capped': True}
        return {'items': found}

    def lib_rename(self, path, new_name):
        new_name = (new_name or '').strip()
        if not new_name or any(c in new_name for c in '\\/:*?"<>|'):
            return {'error': 'A name cannot be empty or contain \\ / : * ? " < > |'}
        new = os.path.join(os.path.dirname(path), new_name)
        if os.path.exists(new):
            return {'error': 'Something with that name already exists here.'}
        try:
            os.rename(path, new)
        except OSError as e:
            return {'error': str(e)}
        return {'ok': True}

    def lib_new_folder(self, parent, name):
        name = (name or '').strip()
        if not name or any(c in name for c in '\\/:*?"<>|'):
            return {'error': 'Please use a valid folder name.'}
        try:
            os.makedirs(os.path.join(parent, name), exist_ok=False)
        except OSError as e:
            return {'error': str(e)}
        return {'ok': True}

    def lib_move(self, paths, initial):
        dest = self.choose_folder(initial)
        if not dest:
            return {'cancelled': True}
        errors = []
        for p in paths:
            target = os.path.join(dest, os.path.basename(p))
            if os.path.exists(target):
                errors.append(f'{os.path.basename(p)} already exists there')
                continue
            try:
                shutil.move(p, target)
            except OSError as e:
                errors.append(f'{os.path.basename(p)}: {e}')
        return {'ok': not errors, 'errors': errors}

    def lib_delete(self, paths):
        errors = []
        for p in paths:
            try:
                if send2trash:
                    send2trash(p)
                elif os.path.isdir(p):
                    shutil.rmtree(p)
                else:
                    os.remove(p)
            except OSError as e:
                errors.append(f'{os.path.basename(p)}: {e}')
        return {'ok': not errors, 'errors': errors, 'recycle': bool(send2trash)}

    # ----------------------------------------------------------- updates
    def quick_update_check(self):
        latest = fetch_latest_ytdlp()
        cur = engine.yt_dlp.version.__version__
        return {'current': cur, 'latest': latest,
                'available': bool(latest and version_tuple(latest) > version_tuple(cur))}

    def full_update_check(self):
        r = check_updates()
        r['ytdlp_available'] = bool(r['ytdlp_latest'] and
                                    version_tuple(r['ytdlp_latest']) > version_tuple(r['ytdlp_current']))
        return r

    def start_update(self, packages):
        """Hand the update to updater.py, which waits for this window to close, updates, and reopens it."""
        if self.busy():
            return {'error': 'Please wait until the downloads finish (or stop them), then update.'}
        pythonw = sys.executable.replace('python.exe', 'pythonw.exe')
        subprocess.Popen([pythonw, os.path.join(APP_DIR, 'updater.py'), str(os.getpid()), *packages],
                         cwd=APP_DIR, creationflags=NO_WINDOW)
        threading.Timer(0.5, self._window.destroy).start()
        return {'ok': True}


ICON_PATH = os.path.join(APP_DIR, 'assets', 'icon.ico')


def main():
    try:  # own taskbar group, so Windows shows our icon rather than Python's
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID('Personal.YouTubeDownloader')
    except Exception:
        pass
    api = Api()
    window = webview.create_window(
        f'{APP_TITLE} {APP_VERSION}', os.path.join(APP_DIR, 'ui', 'index.html'), js_api=api,
        width=1220, height=800, min_size=(1000, 660), background_color='#0c0a14',
        maximized=True)  # opens filling the screen; the restore button still gives a window
    api._window = window

    def on_closing():
        if api.busy():
            return window.create_confirmation_dialog(APP_TITLE, 'Downloads are still running. Quit anyway?')
        return True

    window.events.closing += on_closing
    webview.start(private_mode=False, icon=ICON_PATH, storage_path=os.path.join(APP_DIR, '.webview'))


if __name__ == '__main__':
    main()
