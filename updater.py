"""Runs after the app closes: upgrades packages in .venv, then reopens the app.

Packages can't be replaced while the app has them loaded (Windows locks the files),
so the app hands the work to this small script and exits.
Usage: pythonw updater.py <app_pid> [extra package names...]
"""
import os
import subprocess
import sys
import time

APP_DIR = os.path.dirname(os.path.abspath(__file__))
LOG = os.path.join(APP_DIR, 'update_result.txt')


def pid_alive(pid):
    import ctypes
    handle = ctypes.windll.kernel32.OpenProcess(0x00100000, False, pid)  # SYNCHRONIZE
    if not handle:
        return False
    try:
        return ctypes.windll.kernel32.WaitForSingleObject(handle, 0) == 0x102  # WAIT_TIMEOUT
    finally:
        ctypes.windll.kernel32.CloseHandle(handle)


def main():
    pid = int(sys.argv[1])
    extra = [p for p in sys.argv[2:] if p.lower() not in ('yt-dlp', 'yt_dlp')]
    for _ in range(120):  # wait up to a minute for the app to close
        if not pid_alive(pid):
            break
        time.sleep(0.5)
    time.sleep(1)
    python = sys.executable.replace('pythonw.exe', 'python.exe')
    no_window = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    r = subprocess.run([python, '-m', 'pip', 'install', '--upgrade', 'yt-dlp[default,curl-cffi]', *extra,
                        '--quiet', '--disable-pip-version-check'],
                       capture_output=True, text=True, creationflags=no_window)
    ver = subprocess.run([python, '-c', 'import yt_dlp; print(yt_dlp.version.__version__)'],
                         capture_output=True, text=True, creationflags=no_window).stdout.strip()
    with open(LOG, 'w', encoding='utf-8') as f:
        f.write(('ok' if r.returncode == 0 else 'failed') + '\n' + ver + '\n' + r.stderr[-1500:])
    pythonw = sys.executable.replace('python.exe', 'pythonw.exe')
    subprocess.Popen([pythonw, os.path.join(APP_DIR, 'YouTubeDownloaderApp.pyw')], cwd=APP_DIR)


if __name__ == '__main__':
    main()
