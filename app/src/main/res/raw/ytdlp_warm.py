# yt-dlp kept running between songs (WarmYtDlp.kt). Starting Python and loading yt-dlp takes longer
# than asking about a song, so it's done once. A question is one line of JSON on stdin:
#   {"id": 1, "args": ["-f", "bestaudio"], "url": "https://..."}
# and its answer one line on stdout: {"id": 1, "info": {...}} or {"id": 1, "error": "..."}.
# It ends when stdin is closed, or when LToTS's process is gone (the same thing).
import json
import os
import sys
import threading

out = os.fdopen(os.dup(1), 'w', encoding='utf-8')
os.dup2(2, 1)  # whatever anyone prints goes to the log, never between the answers
sys.path.insert(0, sys.argv[1])
import yt_dlp  # noqa: E402

lock = threading.Lock()


class Log:
    def __init__(self):
        self.errors = []

    def debug(self, msg):
        pass

    def info(self, msg):
        pass

    def warning(self, msg):
        self.errors.append('WARNING: ' + msg)

    def error(self, msg):
        self.errors.append(msg)


def say(answer):
    line = json.dumps(answer)
    with lock:
        out.write(line + '\n')
        out.flush()


def ask(q):
    log = Log()
    try:
        opts = dict(yt_dlp.parse_options(q['args']).ydl_opts)
        opts.update(logger=log, quiet=True, noprogress=True)
        with yt_dlp.YoutubeDL(opts) as y:
            info = y.sanitize_info(y.extract_info(q['url'], download=False))
        say({'id': q['id'], 'info': info, 'log': '\n'.join(log.errors)})
    except BaseException as e:  # (parse_options ends the program on a bad option)
        say({'id': q['id'], 'error': '\n'.join(log.errors + [str(e) or type(e).__name__])})


say({'ready': yt_dlp.version.__version__})
for line in sys.stdin:
    if line.strip():
        threading.Thread(target=ask, args=(json.loads(line),), daemon=True).start()
