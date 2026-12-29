# OWO TIK's warm engine: yt-dlp loaded once and kept ready, so a check costs network time only.
# One JSON request per line in ({"id", "args"}), one JSON answer per line out ({"id", "code", "out", "err"}).
import contextlib, io, json, os, sys

reply = os.fdopen(os.dup(1), 'w', encoding='utf-8')
asks = os.fdopen(os.dup(0), 'r', encoding='utf-8')
null = os.open(os.devnull, os.O_RDWR)
for fd in (0, 1, 2):
    os.dup2(null, fd)                      # nothing but answers may reach TIK, whatever a site's code prints
sys.path.insert(0, sys.argv[1])

import yt_dlp  # noqa: E402

def say(d):
    reply.write(json.dumps(d) + '\n'); reply.flush()

# load the usual sites now, while nobody is waiting
try:
    y = yt_dlp.YoutubeDL({'quiet': True, 'cachedir': False})
    for k in ('Youtube', 'YoutubeTab', 'TikTok', 'TikTokVM', 'Instagram', 'Facebook', 'Twitter', 'Reddit', 'Generic'):
        with contextlib.suppress(Exception):
            y.get_info_extractor(k)
    y._request_director
    y.close()
except Exception:
    pass
say({'id': 0, 'ready': yt_dlp.version.__version__})

for line in asks:
    try:
        q = json.loads(line)
    except ValueError:
        continue
    out, err, code = io.StringIO(), io.StringIO(), 0
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        try:
            p = yt_dlp.parse_options(q['args'])
            with yt_dlp.YoutubeDL(p.ydl_opts) as y:
                saved = p.options.load_info_filename              # answer from details fetched earlier: no internet needed
                code = (y.download_with_info_file(saved) if saved else y.download(p.urls)) or 0
        except SystemExit as e:
            code = e.code if isinstance(e.code, int) else 1
        except yt_dlp.utils.DownloadError as e:
            code = 1
            if not err.getvalue():
                err.write(str(e))
        except BaseException as e:
            code = 1
            err.write(f'ERROR: {type(e).__name__}: {e}')
    say({'id': q.get('id'), 'code': code, 'out': out.getvalue(), 'err': err.getvalue()[-4000:]})
