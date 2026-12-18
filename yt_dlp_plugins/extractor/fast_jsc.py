# Speed-up plugin for yt-dlp, loaded by both the PC app and the Android app.
#
# 1) YouTube makes yt-dlp solve a JavaScript puzzle for every video. Most of that time is
#    spent preparing YouTube's ~2.5 MB player script, which is the same for every video
#    until YouTube ships a new player (about weekly). yt-dlp can keep the prepared script in
#    its cache, but ships with that switched off. This turns it on, so only the first video
#    after a player change pays the cost (Android/QuickJS: ~12 s -> ~1 s per video).
#
# 2) Android only: the bundled Python has no 'requests' library, so yt-dlp opens a new
#    secure connection for each of the ~10 requests it makes per video. If the app put
#    'requests' next to this plugin (pylib folder), use it: connections are then reused.
import os
import sys

try:
    from yt_dlp.extractor.youtube.jsc._builtin import ejs as _ejs

    _ejs.EJSBaseJCP._ENABLE_PREPROCESSED_PLAYER_CACHE = True
except Exception:  # a future yt-dlp may move this; then everything simply runs as before
    pass

_pylib = os.environ.get('YTDL_PYLIB') or os.path.join(
    os.path.dirname(os.path.abspath(__file__)), '..', '..', '..', 'pylib')
if os.path.isdir(_pylib):
    try:
        sys.path.insert(0, os.path.normpath(_pylib))
        import requests
        import urllib3
        import yt_dlp.dependencies as _deps

        # yt-dlp looked for these when it started; tell it they exist now
        _deps.requests, _deps.urllib3 = requests, urllib3
        # Registers yt-dlp's 'requests' handler, which then takes over from plain urllib
        import yt_dlp.networking._requests  # noqa: F401
    except Exception:
        pass
