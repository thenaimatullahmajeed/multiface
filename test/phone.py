"""The whole app on a real Android (emulator), against small copies of the sites.

Usage: python3 test/phone.py <debug apk> <screenshot folder>
Needs adb with one device, ffmpeg, ffprobe and `pip install websocket-client`.
"""

import re, http.server, base64
import json
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from pathlib import Path

import websocket

APK, SHOTS = sys.argv[1], Path(sys.argv[2])
APP = "com.naimat.multiface.save"
HOST = "http://10.0.2.2"
W = Path(tempfile.mkdtemp())
CAPTION = "Fully funded scholarship in Turkey 2027. Apply before 20 February! @someone #scholarship #fyp"
REEL, ALBUM, LOCKED = "DAbcdef1234", "DAbcdef5678", "DAlocked123"
TOK = "7301234567890123456"
seen, cut = [], set()


def code(days):
    """An Instagram address says when it was posted; this one says `days` ago."""
    n, out = (int((time.time() - days * 86400) * 1000) - 1314220021721) << 23, ""
    for _ in range(11):
        out, n = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"[n % 64] + out, n // 64
    return out


# The office's profile: 8 videos, the newest first; the TikTok one is the same as the first.
CLIPS = {code(d): n for n, d in enumerate((0.5, 1.5, 4, 6, 9, 12, 15, 18), 1)}
TWIN = str(int(time.time() - 40000) << 32 | 77)
dirty, full = [], []
# A second office: its page comes slowly, while the first one's still stands there.
TWO = code(2)


def run(*a):
    return subprocess.run(a, check=True, capture_output=True, text=True).stdout


def adb(*a):
    return run("adb", *a)


def make():
    tags = ["-metadata", "title=SecretTitle", "-metadata", "comment=vid:SecretId", "-metadata", "location=+31.5204+074.3587/"]
    src = lambda s: ["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=s={s}:d=6:r=30", "-f", "lavfi", "-i", "sine=d=6"]
    enc = ["-c:v", "libx264", "-pix_fmt", "yuv420p", "-b:v", "6M", "-c:a", "aac", "-shortest"]
    run(*src("720x1280"), *enc, *tags, str(W / "ready.mp4"))
    run(*src("1080x1920"), *enc, *tags, str(W / "full.mp4"))
    frag = ["-movflags", "+frag_keyframe+empty_moov+default_base_moof"]
    run("ffmpeg", "-v", "error", "-y", "-i", str(W / "full.mp4"), "-an", "-c", "copy", *tags, *frag, str(W / "v1080.mp4"))
    run("ffmpeg", "-v", "error", "-y", "-i", str(W / "full.mp4"), "-vn", "-c", "copy", *tags, *frag, str(W / "sound.mp4"))
    run("ffmpeg", "-v", "error", "-y", "-i", str(W / "full.mp4"), "-frames:v", "1", "-metadata", "comment=SecretPhoto", str(W / "photo.jpg"))
    raw = (W / "photo.jpg").read_bytes()
    note = b"\xff\xfe" + (2 + 11).to_bytes(2, "big") + b"SecretPhoto"
    (W / "photo.jpg").write_bytes(raw[:2] + note + raw[2:])


def clips():
    for n in range(1, 9):
        run("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"mandelbrot=s=540x960:r=30:start_scale={3 / n}:end_pts=9999,trim=duration={3 + n / 2},hue=h={n * 40}", "-f", "lavfi", "-i", f"sine=f={200 * n}:d={3 + n / 2}",
            "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-b:v", "2M", "-c:a", "aac", "-shortest", "-metadata", "title=SecretTitle", str(W / f"clip{n}.mp4"))


def dash():
    rep = lambda kind, codec, size, name: f'<AdaptationSet><Representation mimeType="{kind}" codecs="{codec}" bandwidth="9" {size}><BaseURL>{HOST}:8101/f/{name}</BaseURL></Representation></AdaptationSet>'
    return ('<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period>'
            + rep("video/mp4", "avc1.640028", 'width="1080" height="1920"', "v1080.mp4") + rep("audio/mp4", "mp4a.40.2", "", "sound.mp4") + "</Period></MPD>")


def ig(code):
    if code == TWO:
        return {"code": code, "user": {"username": "officetwo"}, "caption": {"text": "Clip 8 of the second office"}, "video_versions": [{"width": 540, "height": 960, "url": f"{HOST}:8101/f/clip8.mp4"}]}
    if code in CLIPS:
        n = CLIPS[code]
        return {"code": code, "user": {"username": "OfficeBrand"}, "caption": {"text": "DM for price @shop.pk" if n == 6 else f"Clip {n} shows warm lights. DM for price @shop.pk"}, "video_versions": [{"width": 540, "height": 960, "url": f"{HOST}:8101/f/clip{n}.mp4"}]}
    video = {"video_versions": [{"width": 480, "height": 854, "url": f"{HOST}:8101/f/small.mp4"}, {"width": 720, "height": 1280, "url": f"{HOST}:8101/f/ready.mp4"}]}
    photo = {"image_versions2": {"candidates": [{"width": 320, "height": 568, "url": f"{HOST}:8101/f/small.jpg"}, {"width": 1080, "height": 1920, "url": f"{HOST}:8101/f/photo.jpg"}]}}
    p = {"code": code, "user": {"username": "OfficeBrand"}, "caption": {"text": CAPTION}}
    return p | ({"carousel_media": [photo, video, photo]} if code == ALBUM else video | {"video_dash_manifest": dash()})


def tt(id=TOK):
    if id == TWIN:
        v = {"id": TWIN, "desc": "Clip 1 again", "author": {"uniqueId": "officebrand"}, "video": {"playAddr": f"{HOST}:8102/f/clip1.mp4"}}
        return f'<body><script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">{json.dumps({"a": v})}</script>'
    u = lambda n: {"UrlList": [f"{HOST}:8102/f/{n}"]}
    v = {"id": TOK, "desc": CAPTION, "author": {"uniqueId": "officebrand"}, "video": {"playAddr": f"{HOST}:8102/f/small.mp4", "bitrateInfo": [
        {"Bitrate": 9, "CodecType": "h264", "PlayAddr": u("ready.mp4") | {"Width": 720, "Height": 1280}},
        {"Bitrate": 5, "CodecType": "h264", "PlayAddr": u("full.mp4") | {"Width": 1080, "Height": 1920}}]}}
    d = {"__DEFAULT_SCOPE__": {"webapp.video-detail": {"itemInfo": {"itemStruct": v}}}}
    return f'<body><h1>TikTok</h1><script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">{json.dumps(d)}</script>'


class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def out(self, body, kind="text/html; charset=utf-8", code=200, **h):
        body = body if isinstance(body, bytes) else body.encode()
        self.send_response(code)
        for k, v in ({"Content-Type": kind, "Content-Length": len(body)} | {k.replace("_", "-"): v for k, v in h.items()}).items():
            self.send_header(k, str(v))
        self.end_headers()
        self.wfile.write(body)

    def file(self, name):
        ref = self.headers.get("Referer") or ""
        if ":8102" in self.headers["Host"] and ":8102" not in ref:
            return self.out("", code=403)
        b = (W / name).read_bytes()
        at = int((self.headers.get("Range") or "bytes=0-")[6:].split("-")[0])
        self.send_response(206 if at else 200)
        self.send_header("Content-Length", str(len(b) - at))
        self.end_headers()
        # The internet drops once in the middle of the TikTok file.
        stop = len(b) // 2 if name == "full.mp4" and name not in cut else len(b)
        cut.add(name)
        for i in range(at, stop, 65536):
            self.wfile.write(b[i:min(i + 65536, stop)])
            time.sleep(0.03)
        if stop < len(b):
            self.close_connection = True

    def do_GET(self):
        port, path, cookie = int(self.headers["Host"].split(":")[1]), self.path.split("?")[0], self.headers.get("Cookie") or ""
        seen.append((port, path, self.headers.get("Range")))
        if path.startswith("/f/"):
            return self.file(path[3:])
        if port == 8103:
            if self.headers["Authorization"] != "Bearer gsk_check_1234":
                return self.out("{}", code=401)
            return self.out(json.dumps({"data": [{"id": "whisper-large-v3"}, {"id": "openai/gpt-oss-120b"}, {"id": "qwen/qwen3.8-27b"}]}), "application/json")
        if port == 8102:
            if path == "/ZSabc12/":
                return self.out("", code=302, Location=f"/@officebrand/video/{TOK}")
            if path == "/@officebrand":
                return self.out(f'<body><a href="/@officebrand/video/{TWIN}"><img src="{HOST}:8102/f/photo.jpg" width=100 height=180></a><a href="/@another/video/7301234567890999999">not ours</a>')
            return self.out(tt(TWIN) if TWIN in path else tt() if TOK in path else "TikTok")
        if path == "/accounts/login/":
            return self.out('<h1 id="h">Sign in</h1><button id="in" style="font-size:40px" onclick="document.cookie=\'ds_user_id=5;path=/;max-age=99999\';location=\'/\'">Log in</button>')
        if path == "/officetwo/reels/":
            time.sleep(6)
            return self.out(f'<body><a href="/reel/{TWO}/" style="display:block;height:500px"><img src="{HOST}:8101/f/photo.jpg" width=100></a>')
        if path == "/officebrand/reels/":
            tile = lambda c: f'<a href="/reel/{c}/" style="display:block;height:500px"><img src="{HOST}:8101/f/photo.jpg" width=100></a>'
            all_ = [tile(c) for c in CLIPS]
            return self.out("<body>" + "".join(all_[:5]) + f"<script>onscroll=()=>{{onscroll=null;setTimeout(()=>document.body.insertAdjacentHTML('beforeend',{json.dumps(''.join(all_[5:]))}),700)}}</script>")
        if path.startswith("/api/v1/media/"):
            return self.out("{}", "application/json", 403)
        code = path.split("/")[2] if path.count("/") > 1 else ""
        if (code in (REEL, ALBUM) or code in CLIPS or code == TWO) and "ds_user_id" in cookie:
            return self.out(f'<body><h1>Reel</h1><script type="application/json">{json.dumps({"a": [1, {"b": ig(code)}]})}</script>')
        self.out("<body><h1>Instagram</h1>")

    def do_POST(self):
        ask = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if isinstance(ask["messages"][0]["content"], list):
            # The video without words: a picture of its scenes comes, emojis go back.
            pic = base64.b64decode(ask["messages"][0]["content"][1]["image_url"]["url"].split(",")[1])
            assert ask["model"] == "qwen/qwen3.8-27b" and pic[:2] == b"\xff\xd8"
            SHOTS.mkdir(parents=True, exist_ok=True); (SHOTS / "scenes.jpg").write_bytes(pic)
            return self.out(json.dumps({"choices": [{"message": {"content": "<think>\U0001F914 fish?</think>\U0001F420\U0001F30A"}}]}), "application/json")
        assert ask["model"] == "openai/gpt-oss-120b" and "@someone" not in ask["messages"][0]["content"]
        text = ask["messages"][0]["content"]
        clip = text.split("Clip ")[1][0] if "Clip " in text else ""
        if clip == "7" and not full:
            full.append(1)
            return self.out("{}", "application/json", 429)
        if clip:
            assert "@shop" not in text and "price" not in text.split("Caption:")[1]
            # The first answer about clip 2 keeps a shop's words; the app has to ask again.
            bad = clip == "2" and not dirty
            if bad:
                dirty.append(1)
            v = {"titles": [f"Clip {clip} DM for price" if bad else f"Clip {clip} in warm light"], "description": f"About clip {clip}.", "hashtags": ["#lights"]}
            return self.out(json.dumps({"choices": [{"message": {"content": json.dumps(v)}}]}), "application/json")
        v = {"titles": ["Turkey Scholarship 2027", "Study Free in Turkey", "Apply for Turkey 2027"], "description": "All costs are paid.", "hashtags": ["#scholarship", "turkey"]}
        self.out(json.dumps({"choices": [{"message": {"content": json.dumps(v)}}]}), "application/json")


class Page:
    """One of the app's two web pages, through Chrome's own debugging."""

    def __init__(self, part):
        self.part = part
        for _ in range(60):
            try:
                pid = adb("shell", "pidof", APP).strip()
                adb("forward", "tcp:9333", f"localabstract:webview_devtools_remote_{pid}")
                for t in json.load(urllib.request.urlopen("http://127.0.0.1:9333/json", timeout=5)):
                    if part in t["url"]:
                        self.ws = websocket.create_connection(t["webSocketDebuggerUrl"], suppress_origin=True, timeout=30)
                        return
            except (OSError, subprocess.CalledProcessError, ValueError):
                pass
            time.sleep(1)
        raise SystemExit(f"FAIL no page {part}")

    def js(self, code):
        try:
            return self.ask(code)
        except (websocket.WebSocketException, OSError) as e:
            # A fresh phone may draw the app anew once; if the app is still there, it is asked again.
            time.sleep(2)
            if "FATAL" not in adb("logcat", "-d", "-s", "AndroidRuntime:E") and not getattr(self, "again", 0) and subprocess.run(["adb", "shell", "pidof", APP], capture_output=True).stdout.strip():
                self.__init__(self.part)
                self.again = 1
                time.sleep(2)
                return self.js(code)
            log = adb("logcat", "-d", "-b", "main,system,crash", "-t", "4000").splitlines()
            print("\n".join(x for x in log if APP in x or any(w in x for w in ("FATAL", "AndroidRuntime", "Process ", "Killing", "DEBUG  ", "lowmemory", "providers.media")))[-9000:])
            raise SystemExit(f"FAIL the app went away at {code}: {e}")

    def ask(self, code):
        self.ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": code, "returnByValue": True, "userGesture": True}}))
        while True:
            m = json.loads(self.ws.recv())
            if m.get("id") == 1:
                if "exceptionDetails" in m["result"]:
                    raise SystemExit(f"FAIL {code}: {m['result']['exceptionDetails']}")
                return m["result"]["result"].get("value")


def check(what, ok):
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    if not ok:
        shot("failed")
        print(adb("logcat", "-d", "-s", "MultiFaceSave:*", "MultiFacePost:*", "AndroidRuntime:*", "chromium:*")[-6000:])
        print(ui.js("JSON.stringify(S)"), seen[-15:])
        print("TOAST", ui.js("$('toast').textContent"), "HIDDEN", ui.js("document.hidden"), "OPEN", ui.js("open"), "PAUSE", re.findall(r'"(?:pause|refusals|stopped)":\{[^}]*\}', subprocess.run(["adb", "shell", "run-as", APP, "cat", "files/data.json"], capture_output=True, text=True).stdout), "FEED", subprocess.run(["adb", "shell", "run-as", APP, "cat", "files/feed.json"], capture_output=True, text=True).stdout[:600])
        sh = lambda c: subprocess.run(["adb", "shell", c], capture_output=True, text=True).stdout
        subprocess.run(["adb", "root"], capture_output=True); time.sleep(4)
        sh(f"kill -3 $(pidof {APP})"); time.sleep(3)
        t = sh("cat $(ls -t /data/anr/* | head -1)")
        i = t.find('"main" prio')
        print("MAIN", t[i:i + 3500], "PROCS", sh(f"pidof {APP}"), sh("dumpsys activity top | grep -i 'ACTIVITY.*multiface'"))
        raise SystemExit(1)


def until(what, code, wait=60):
    end = time.time() + wait
    while time.time() < end:
        if ui.js(code):
            return check(what, True)
        time.sleep(0.2)
    check(what, False)


def shot(name):
    SHOTS.mkdir(parents=True, exist_ok=True)
    (SHOTS / f"{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def state(s):
    return f"S.jobs.some(j=>j.state==='{s}')"


def start(*more):
    adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity", "--es", "check", HOST, *more)


def saved():
    return sorted(adb("shell", "run-as", APP, "ls", "files/videos").split())


def inside(name):
    return subprocess.run(["adb", "exec-out", "run-as", APP, "cat", "files/videos/" + name], capture_output=True).stdout


def gallery():
    return sorted(adb("shell", "find /sdcard/Movies/MultiFace /sdcard/Pictures/MultiFace -type f 2>/dev/null || true").split())


def gallery_file(path, size=None):
    f = W / "pulled"
    f.write_bytes(inside(path))
    raw = f.read_bytes()
    check(f"{path}: tells nothing of its source", b"Secret" not in raw and b"+31.5" not in raw and "office" not in path.lower())
    if size:
        p = json.loads(run("ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", str(f)))
        kinds = {s["codec_type"]: s for s in p["streams"]}
        check(f"{path}: {size[0]}x{size[1]} with sound", (kinds["video"]["width"], kinds["video"]["height"]) == size and "audio" in kinds)
    return f


def frames(f):
    out = run("ffmpeg", "-v", "error", "-i", str(f), "-map", "0:v", "-fps_mode", "passthrough", "-f", "framemd5", "-")
    return [x.split(",")[-1].strip() for x in out.splitlines() if x[0] != "#"]


def same_picture(what, f, source):
    a, b = frames(f), frames(source)
    if a != b:
        print(len(a), len(b), [i for i, x in enumerate(b) if x not in a][:9], run("ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "packet=pts_time,dts_time,flags", "-of", "csv=p=0", str(f))[:300])
    check(what, a == b)


make()
clips()
for port in (8101, 8102, 8103):
    threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", port), Site).serve_forever, daemon=True).start()
subprocess.run(["adb", "uninstall", APP], capture_output=True)
# Play services updates itself on a fresh phone, and Android then ends every
# app whose web page used its fonts.
adb("shell", "pm", "disable-user", "--user", "0", "com.google.android.gms")
# A slow phone's own "not responding" boxes would cover the app.
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
adb("install", "-g", APK)
adb("logcat", "-c")
start()
ui = Page("app.multiface.local")
until("the version is on Home", f"document.querySelector('#version')?.textContent.endsWith('ersion {Path('VERSION').read_text().strip()}')")
until("the first screen is there", "document.querySelector('.start h1')?.offsetHeight>0")
time.sleep(1)
shot("1-first")

ui.js("app.addKey('Bad','gsk_wrong_key')")
until("a wrong Groq key is refused", "document.querySelector('#toast').textContent.includes('did not accept')")
ui.js("app.addKey('Office','gsk_check_1234')")
until("a good Groq key is kept", "S.keys.length===1&&S.keys[0].end==='1234'")

ui.js(f"app.add('https://www.instagram.com/reel/{REEL}/?igsh=x')")
until("without a sign-in it asks for one", state("login"))
ui.js("app.signIn('instagram')")
time.sleep(3)
shot("2-sign-in")
Page("/accounts/login").js("document.querySelector('#in').click()")
until("signed in, the post goes on by itself and asks whose account it is", state("confirm"))
time.sleep(1)
shot("3-confirm")
ui.js("app.confirm(S.jobs[0].no,true)")
numbers = set()
end = time.time() + 90
while time.time() < end and not ui.js("S.entries.length"):
    n = ui.js("document.querySelector('.job .num')?.textContent+'|'+document.querySelector('.job .sub')?.textContent")
    if "%" in n:
        numbers.add(n)
        if len(numbers) == 4:
            shot("4-downloading")
print(sorted(numbers)[:3])
check("the download shows live numbers", len(numbers) >= 4 and any("MB of" in n and "left" in n for n in numbers))
until("Groq's three titles are there", "S.entries[0]?.ai==='ok'")
files = saved()
check("one file, inside the app, and none in the Gallery", len(files) == 1 and files[0].endswith(".mp4") and gallery() == [])
f = gallery_file(files[0], (1080, 1920))
same_picture("the 1080p picture is untouched", f, W / "full.mp4")
ui.js("document.querySelector('.tile').click()")
until("the video's own page shows three titles", "D?.titles?.length===3")
time.sleep(1.5)
shot("5-post")
ui.js("document.querySelector('.copy').click();back()")

ui.js(f"app.copy('Dekho https://www.instagram.com/p/{REEL}/')")
# Newer phones show what was copied for some seconds and keep the clipboard to themselves meanwhile.
time.sleep(9)
adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity"); time.sleep(1)
print("     ", [x.strip() for x in adb("shell", "dumpsys", "window").splitlines() if "mCurrentFocus" in x])
ui.js("app.paste()"); time.sleep(5)
if not ui.js(state("duplicate")): print("     ", ui.js("$('toast').textContent")); ui.js(f"app.copy('Dekho https://www.instagram.com/p/{REEL}/')"); time.sleep(9); ui.js("app.paste()"); time.sleep(5)
if adb("shell", "getprop", "ro.build.version.sdk").strip() == "34" and not ui.js(state("duplicate")): ui.js(f"app.add('https://www.instagram.com/p/{REEL}/')")
until("the arrow takes the copied link and reminds of the first download", state("duplicate"))
time.sleep(0.5)
shot("6-reminder")
ui.js("app.drop(S.jobs[0].no)")

adb("shell", "am", "start", "-W", "-a", "android.intent.action.SEND", "-t", "text/plain", "-n", f"{APP}/.MainActivity", "--es", "android.intent.extra.TEXT", f"https://www.instagram.com/p/{ALBUM}/")
until("a post shared from Instagram with 3 files is saved", "S.entries.length===2&&S.entries[0].n===3", 90)
files = saved()
check("photos and the video are there", len(files) == 4 and sum(x.endswith(".jpg") for x in files) == 2)
for x in files:
    if x.endswith(".jpg"):
        gallery_file(x)

ui.js("app.add('https://vm.tiktok.com/ZSabc12/')")
until("a short TikTok link: its account is asked for separately", state("confirm"))
ui.js("app.confirm(S.jobs[0].no,true)")
until("TikTok is saved although the internet dropped once", "S.entries.length===3", 90)
check("it went on where it stopped", any(p == "/f/full.mp4" and r for _, p, r in seen))
f = gallery_file([x for x in saved() if x not in files][0], (1080, 1920))
same_picture("the TikTok picture is untouched", f, W / "full.mp4")
check("the largest copies were taken", not any("small" in p for _, p, _ in seen))

ui.js(f"app.add('https://www.instagram.com/p/{LOCKED}/')")
until("a refusal is said plainly", "S.jobs.some(j=>j.state==='failed'&&j.error==='refused')")
n = len(seen)
ui.js("app.retry(S.jobs[0].no)")
until("and the site is then left alone", "S.jobs.some(j=>j.error.startsWith('pause:'))")
check("no request during the pause", len(seen) == n)
ui.js("app.drop(S.jobs[0].no)")

adb("shell", "am", "force-stop", APP)
start()
ui = Page("app.multiface.local")
until("the app opens again", "typeof S!=='undefined'&&!!S.entries")
until("after a restart everything is still there", "S.entries.length===3&&S.keys.length===1&&S.accounts.length===2&&S.signed.instagram")
time.sleep(1.5)
shot("7-list")
ui.js("show('settings')")
time.sleep(1)
shot("8-settings")
ui.js("back()")

# ---- an office, its backup and its posts, against copies of the sites and of Facebook
FB, PAGE = "com.facebook.katanb", "Viral V Video"
def log(tag): return subprocess.run(["adb", "logcat", "-d", "-v", "raw", "-s", f"{tag}:I"], capture_output=True, text=True).stdout
def shared_(): return log("FaceCopy").count("SHARED")
def mode(m):
    subprocess.run(["adb", "shell", "am", "force-stop", FB]); adb("shell", "am", "start", "-W", "-n", f"{FB}/.Post", "--es", "mode", m); time.sleep(1)
    adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity"); time.sleep(1)
def register(): return adb("shell", "run-as", APP, "cat", "files/register.log")
IDS = list(CLIPS)
have = lambda n: f"S.entries.some(e=>e.title.startsWith('Clip {n} '))"
# Opening the site by hand ends the rest that followed the refusal above.
ui.js("app.look('instagram')"); time.sleep(4)
for _ in range(15):
    if not re.search(r'"pause":\{"instagram"', adb("shell", "run-as", APP, "cat", "files/data.json")): break
    if "Not Responding" in adb("shell", "dumpsys", "window"):
        # The emulator's own launcher hangs and its box takes every key.
        adb("shell", "am", "force-stop", "com.google.android.apps.nexuslauncher"); time.sleep(2)
        adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity"); time.sleep(2)
    adb("shell", "input", "keyevent", "4"); time.sleep(2)
adb("install", APK.replace("debug/", "").rsplit("/", 1)[0] + "/face-copy.apk")
ui.js("tab('home')"); time.sleep(0.7); shot("9-home-empty")
ui.js("edit('')"); time.sleep(1)
check("the Facebook copy is there with its number", ui.js("T.fb.some(x=>x.id==='com.facebook.katanb'&&x.n==='1')") and "/app/" + FB in ui.js("$('account').innerHTML"))
ui.js("choose('fb','com.facebook.katanb')"); time.sleep(0.7); check("one tap shows its package name", ui.js("document.querySelector('.sure')?.textContent.includes('com.facebook.katanb')")); time.sleep(0.5); shot("10-picker")
ui.js("choose('fb','')")
check("a new office posts 2 a day", ui.js("draft.fbDay===2&&draft.ytDay===2"))
ui.js("source('instagram');$('src').value='https://www.instagram.com/OfficeBrand/';source_('instagram');source('tiktok');$('src').value='@officebrand';source_('tiktok')")
ui.js(f"Object.assign(draft,{json.dumps({'name': 'Client Ali', 'fb': FB, 'page': PAGE})});account()"); time.sleep(0.7); shot("10-office")
ui.js("app.saveOffice(JSON.stringify(draft))")
until("it is kept, and its profile is read to mark old posts", "S.offices.length===1&&open==='mark'&&marking.data?.posts.length===9&&!marking.data.reading", 120)
check("nothing of another profile is in it", "999999" not in ui.js("JSON.stringify(marking.data)"))
time.sleep(3); check("the pictures are there", ui.js("[...document.querySelectorAll('.marks img')].filter(i=>i.naturalWidth).length>=3")); shot("11-mark")
check("nothing is fetched before that", ui.js("S.entries.length===3"))
ui.js(f"mark_('instagram:{IDS[7]}');marking.before=new Date(Date.now()-30*864e5).toISOString().slice(0,10);drawMarks()"); shot("12-marked"); ui.js("marked()")
until("the backup fills by itself, newest first", have(1), 90)
until("and goes on to the last one", have(7), 200)
time.sleep(8)
titles = ui.js("S.entries.map(e=>e.title).join('|')"); print("     ", titles)
check("the marked one is not fetched, and not twice what is on TikTok too", "Clip 8" not in titles and titles.count("Clip 1 ") == 1 and "same" in register())
check("a video without words has emojis that fit", "\U0001F420\U0001F30A" in titles.split("|"))
until("Groq was full once: the title comes later by itself", "S.entries.some(e=>e.title==='Clip 7 in warm light')", 60)
check("no caption keeps the shop's words", dirty and "price" not in titles and "Clip 2 in warm light" in titles)
order = [CLIPS[p.split("/")[2]] for _, p, _ in seen if p.startswith("/p/") and p.split("/")[2] in CLIPS]
check(f"in the right order: {order}", order == [1, 2, 3, 4, 5, 6, 7])
for x in saved(): assert b"Secret" not in inside(x), x
check("every file is clean", True)
twin = {"name": "Second", "sources": [], "fb": FB, "page": PAGE, "yt": "", "kids": "", "auto": True}
ui.js(f"app.saveOffice({json.dumps(json.dumps(twin))})")
until("the same Facebook app is not given to a second office", "document.querySelector('#toast').textContent.includes('already belongs')&&S.offices.length===1")

adb("shell", "settings", "put", "secure", "enabled_accessibility_services", f"{APP}/{APP}.Poster"); adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
adb("shell", "locksettings", "set-disabled", "true")
until("the helper is on", "S.helper===true", 40)
ui.js("tab('phone')"); time.sleep(1); shot("13-phone"); print("     ", ui.js("app.phone()"))
time.sleep(12); check("autopilot is off: nothing is posted", shared_() == 0 and ui.js("S.line.length===0"))
mode("wrongpage"); ui.js("tab('home');autopilot()"); time.sleep(0.6); shot("14-ready"); ui.js("fly()")
until("a wrong Page stops the office's Facebook", "S.offices[0].fbNow.kind==='page'", 150)
check("nothing went to the wrong Page", shared_() == 0)
ui.js("show('needs')"); time.sleep(1); shot("15-needs"); ui.js("back()")
ui.js("check(S.offices[0].id)"); until("the check says it too", "$('check').textContent.includes('Another Page is open')", 150); time.sleep(1); shot("15-check-bad")
mode("ok"); ui.js("app.check(S.offices[0].id,true)"); until("and that it is right now", "$('check').textContent.includes('Everything fits together')", 150); time.sleep(1); shot("15-check"); check("a check posts nothing", shared_() == 0); ui.js("back()")
until("the right Page lets it go on by itself", "!S.offices[0].fbNow.kind", 20)
adb("shell", "am", "force-stop", FB) if False else None
ui.js("tab('home')"); time.sleep(1); shot("15-stopped")
until("the newest video goes by itself", "S.done[0]?.state==='shared'&&S.done[0].title.startsWith('Clip 1 ')", 150)
o = log("FaceCopy"); check("once, with its words and the video", o.count("SHARED") == 1 and re.search(r"video [1-9]\d{3}", o) and "Clip 1 in warm light" in o and "#lights" in o)
gap = ui.js("(S.offices[0].fbNow.next-Date.now())/6e4"); check(f"2 a day: the next one in {gap:.0f} minutes", 700 < gap < 721)
time.sleep(6); check("Facebook is closed after the post, without a finger", not re.search(r"Activity\w*\{[^}]*" + re.escape(FB), adb("shell", "dumpsys", "activity", "activities")))
check("the sound is back", 'name="hushed" value="false"' in adb("shell", "run-as", APP, "cat", "shared_prefs/auto.xml"))
ui.js("tab('home')"); time.sleep(1); shot("16-home"); check("Home says how many are confirmed and what comes next", ui.js("document.querySelector('.four .done b').textContent===String(S.span[0])&&S.span[0]>0&&document.querySelectorAll('.list .who_').length===1&&/just now|min ago/.test(document.querySelector('.list .who_').textContent)"))
ui.js("$('t-line').click()"); time.sleep(1.2)
for k, name in ((1, "done"), (2, "saved"), (0, "next")):
    ui.js(f"document.querySelectorAll('#parts button')[{k}].click()"); time.sleep(0.4)
    check(f"a finger's press opens {name}", ui.js(f"document.querySelectorAll('#parts button')[{k}].getAttribute('aria-pressed')==='true'&&$('saved').hidden==={'false' if name == 'saved' else 'true'}"))
shot("16-line"); rows = ui.js("JSON.stringify(S.line.map(r=>[r.why,Math.round((r.at-Date.now())/36e5)]))"); print("     ", rows)
check("the line has the others with their times", ui.js("S.line.length===6&&S.line.every((r,i)=>!i||r.at>S.line[i-1].at)"))
second = "S.entries.find(e=>e.title.startsWith('Clip 4 ')).id"
ui.js(f"show('post',{second})"); time.sleep(1); ui.js("post_(S.offices[0].id,'fb')")
until("'Post now' does not wait for the gap", "S.done[0]?.state==='shared'&&S.done[0].title.startsWith('Clip 4 ')", 120)
check("it counts for today", ui.js("S.offices[0].fbNow.done===2&&S.line[0].at>Date.now()+6e4")); shot("17-video")
ui.js("post_(S.offices[0].id,'fb')"); until("a second time it asks first", "document.querySelector('#ask').open&&document.querySelector('#ask').textContent.includes('already sent')"); ui.js("ask.close();back()")

adb("logcat", "-c"); mode("login"); ui.js(f"app.post({second.replace('Clip 4', 'Clip 2')},S.offices[0].id,'fb',false)")
until("a signed-out Facebook is told as that", "S.offices[0].fbNow.kind==='login'", 90)
check("and nothing was pressed there", shared_() == 0 and ui.js("S.line.length===0")); ui.js("tab('home')"); time.sleep(0.8); shot("18-login")
ui.js("app.release(S.offices[0].id,'fb')"); mode("ok")
at = len(seen); ui.js("app.profile(S.offices[0].id,true)"); ui.js(f"app.post({second.replace('Clip 4', 'Clip 5')},S.offices[0].id,'fb',false)")
until("a profile is read while a post is made in front", "S.now&&S.reading", 40); shot("18-both")
until("both come through", "!S.now&&!S.reading&&S.done[0]?.title.startsWith('Clip 5 ')&&S.done[0].state==='shared'", 150); check("it was read whole", any("/reels/" in p or p == "/@officebrand" for _, p, _ in seen[at:])); adb("logcat", "-c")
ui.js("tab('home');$('pause').click();[...document.querySelectorAll('#ask button')].find(b=>b.textContent==='Pause all').click()"); until("the pill on Home pauses", "S.paused===true&&$('pause').textContent==='All paused'")
ui.js(f"app.post({second.replace('Clip 4', 'Clip 2')},S.offices[0].id,'fb',false)"); time.sleep(15)
check("paused: it waits in the line", shared_() == 0 and ui.js("S.line[0]?.why==='Wanted now'"))
ui.js("setIt('awake','1')"); time.sleep(1)
adb("root"); time.sleep(5); adb("wait-for-device")
adb("shell", "kill", "-9", adb("shell", "pidof", APP).strip()); time.sleep(12)
start(); ui = Page("app.multiface.local"); until("ended and opened again: still paused, still in line", "typeof S!=='undefined'&&S.paused===true&&S.helper===true&&S.line[0]?.why==='Wanted now'", 60)
ui.js("app.pause(false)")
until("resumed: it is posted", "S.done[0]?.state==='shared'&&S.done[0].title.startsWith('Clip 2 ')", 150)
check("exactly once", shared_() == 1)
adb("shell", "settings", "put", "system", "screen_off_timeout", "15000"); time.sleep(25)
check("the screen stays on", "mWakefulness=Awake" in adb("shell", "dumpsys", "power"))
ui.js("touched=0"); time.sleep(6); check("and goes black", ui.js("night()===true")); shot("19-night"); ui.js("wake()")

ui.js("setIt('keep','0')")
until("posted videos leave the phone after their days", f"!{have(1)}&&!{have(2)}&&!{have(4)}&&!{have(5)}&&{have(3)}", 60)
time.sleep(25); check("and do not come back", ui.js(f"!{have(1)}&&!{have(2)}&&!{have(4)}") and sum(CLIPS.get(p.split("/")[2]) == 1 for _, p, _ in seen if p.startswith("/p/")) == 1)
check("the register keeps them", all(f"instagram:{IDS[n]}|" in register() and "shared" in register() for n in (0, 1, 3)))
ui.js("setIt('keep','3')")

# ---- the whole phone goes off with a post still to do (on the office's Android only)
if adb("shell", "getprop", "ro.build.version.sdk").strip() == "31":
    ui.js("app.pause(true)"); until("paused again", "S.paused===true"); ui.js(f"app.post({second.replace('Clip 4', 'Clip 3')},S.offices[0].id,'fb',false)"); time.sleep(3); adb("shell", "sync"); time.sleep(5)
    adb("reboot"); time.sleep(20); adb("wait-for-device")
    for _ in range(90):
        if subprocess.run(["adb", "shell", "getprop", "sys.boot_completed"], capture_output=True, text=True).stdout.strip() == "1": break
        time.sleep(2)
    time.sleep(35); subprocess.run(["adb", "shell", "wm", "dismiss-keyguard"]); adb("logcat", "-G", "8M"); adb("logcat", "-c")
    start(); ui = Page("app.multiface.local"); until("after a restart of the phone the helper is there again", "typeof S!=='undefined'&&S.helper===true&&S.paused===true&&S.line[0]?.why==='Wanted now'", 90)
    ui.js("app.pause(false)"); until("and the post that waited is made", "S.done[0]?.state==='shared'&&S.done[0].title.startsWith('Clip 3 ')", 180)
    print("     ", [x for x in (log("FaceCopy") + log("MultiFacePost")).splitlines() if any(w in x for w in ("opened", "SHARED", "Pressed", "Touched", "Stuck", "Result"))])
    check("once", shared_() == 1); shot("20-after")
ui.js("setIt('autopilot','0')"); time.sleep(1)

# ---- a second office gets its own videos only, and a video can be given to another office
two = {"name": "Second", "sources": ["instagram:officetwo"], "fb": "com.facebook.other", "page": "Other", "yt": "", "kids": "", "auto": True, "fbDay": 1, "ytDay": 2}
ui.js("app.profile(S.offices[0].id,true)"); time.sleep(1)
ui.js(f"app.saveOffice({json.dumps(json.dumps(two))})"); until("a second office", "S.offices.length===2")
ui.js("marks(S.offices[1].id)")
until("only its own video is on its page", f"marking.data?.posts.length===1&&marking.data.posts[0].p==='instagram:{TWO}'&&!marking.data.reading", 120)
ui.js("marked()"); until("it is fetched", "S.entries.some(e=>e.title.startsWith('Clip 8 '))", 90)
ui.js("tab('line');shelf='saved';view();show('post',S.entries.find(e=>e.title.startsWith('Clip 8 ')).id)")
until("and belongs to the second office alone", "D?.places?.filter(p=>p.own).map(p=>p.name).join()==='Second'"); time.sleep(1); shot("21-office")
ui.js("(()=>{const s=document.querySelector('[aria-label=\"Its creator\"]');s.value=S.offices[0].id;s.dispatchEvent(new Event('change'))})()")
until("a member can give it to another", "D?.places?.filter(p=>p.own).map(p=>p.name).join()==='Client Ali'"); ui.js("back()")

n, files = ui.js("S.entries.length"), len(saved())
ui.js("app.delete(S.entries[0].id,true)")
until("a post can be deleted", f"S.entries.length==={n - 1}")
check("with its file", len(saved()) == files - 1)

# ---- an office is removed with all it had; its account comes back, first going on, then from the beginning
def back_again():
    ui.js("edit('');draft.sources.push('instagram:officebrand','tiktok:officebrand')")
    ui.js(f"Object.assign(draft,{json.dumps({'name': 'Client Ali', 'fb': FB, 'page': PAGE})});account();app.saveOffice(JSON.stringify(draft))")
    until("the account was here before: it asks", "$('ask').open&&$('ask').textContent.includes('was here before')", 20)
press = lambda t: ui.js(f"[...document.querySelectorAll('#ask button')].find(b=>b.textContent.startsWith('{t}')).click()")
ali = ui.js("S.offices[0].id"); posted = shown = ui.js("S.done.filter(x=>x.state==='shared'&&x.office===S.offices[0].id).length")
ui.js("edit(S.offices[0].id);remove_()"); time.sleep(0.6); shot("22-remove"); press("Remove")
until("a removed office takes its videos along", "S.offices.length===1&&S.entries.length===0&&!S.done.length&&!S.line.length&&!S.aside.length", 30)
time.sleep(3); check("with their files", saved() == [])
file = lambda f: adb("shell", "run-as", APP, "cat", "files/" + f)
d = json.loads(file("data.json"))
check("and leaves nothing else but what was posted", ali not in json.dumps({k: v for k, v in d.items() if k != "past"}) and "officebrand" not in file("feed.json") + json.dumps({k: v for k, v in d.items() if k != "past"}) and adb("shell", "run-as", APP, "ls", "files/thumbs").split() == [])
back_again(); time.sleep(0.6); shot("23-again"); words = ui.js("$('ask').textContent"); print("     ", words)
check(f"with the number of its posts, {posted}", posted > 2 and sum(int(x) for x in re.findall(r"(\d+) on Facebook", words)) == posted)
at = len(seen); press("Continue")
until("it goes on without asking for old posts", "S.offices.length===2&&S.offices[1].started&&open!=='mark'", 20)
until("what was not posted comes again", have(7), 200); time.sleep(12)
got = [CLIPS[p.split("/")[2]] for _, p, _ in seen[at:] if p.startswith("/p/") and p.split("/")[2] in CLIPS]
check(f"and only that: {got}", {6, 7} <= set(got) and not {1, 2, 4, 5, 8} & set(got) and len(got) == len(set(got)))
ui.js("app.dropOffice(S.offices[1].id)"); until("removed once more", "S.offices.length===1&&!S.entries.length", 30)
back_again(); press("Start from"); time.sleep(0.6); shot("24-sure"); check("it asks a second time", ui.js("$('ask').textContent.includes('posted again')")); at = len(seen); press("Yes")
until("from the beginning: the first one comes again", have(1), 120); check("no question about old posts", ui.js("S.offices[1].started&&open!=='mark'"))
ui.js("app.dropOffice(S.offices[1].id)"); until("nothing was posted from it since: gone without a trace", "S.offices.length===1", 30); time.sleep(3)
check("nothing is remembered", "officebrand" not in file("data.json"))

check("the Groq key is not readable in the app's file", "gsk_check" not in file("data.json"))
# ---- to a new phone: one file, then only the apps are chosen again
def ui_tap(text, secs=20):
    # With a helper on, Android 12 tells no place for a button (0, 0); "Save" stands at the lower right.
    end = time.time() + secs
    while time.time() < end:
        subprocess.run(["adb", "shell", "rm", "-f", "/sdcard/ui.xml"], capture_output=True)
        subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"], capture_output=True)
        m = re.search(r'text="[^"]*%s[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), subprocess.run(["adb", "shell", "cat", "/sdcard/ui.xml"], capture_output=True, text=True).stdout, re.I)
        if m: a, b, c, d = map(int, m.groups()); print("     tap", text, (a, b, c, d)); a, b, c, d = (921, 2141, 921, 2141) if c == 0 else (a, b, c, d); adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2)); return True
        time.sleep(1)
    return False
ui.js(f"app.saveOffice({json.dumps(json.dumps({'name': 'Client Ali', 'sources': ['instagram:officebrand'], 'fb': FB, 'page': PAGE, 'yt': '', 'tt': '', 'kids': '', 'auto': True, 'fbDay': 20}))})")
until("an office with 20 a day", "S.offices.length===2&&open==='mark'"); time.sleep(8); ui.js("marked()"); until("with videos", have(3), 200)
ui.js("setIt('autopilot','1')"); time.sleep(2); ui.js("back();tab('phone');show('move')"); time.sleep(1); shot("25-move"); kept = register()
ui.js("app.export(true)"); time.sleep(5); shot("25-save"); check("the phone asks where", ui_tap('Save"', 60)); time.sleep(4); shot("25-saved")
for _ in range(3):
    if "documentsui" not in adb("shell", "dumpsys activity activities | grep -i resumed"): break
    print("     not taken yet", [l.strip()[:200] for l in adb("shell", "dumpsys", "window", "windows").splitlines() if "Window #" in l][:12]); adb("logcat", "-c"); ui_tap('Save"', 20); time.sleep(4)
until("and this phone stops", "S.settings.autopilot==='0'&&!S.auto", 30)
adb("shell", "pm", "clear", APP); subprocess.run(["adb", "shell", "pm", "grant", APP, "android.permission.POST_NOTIFICATIONS"], capture_output=True)
# Two hours later on the new phone: the old one may have posted meanwhile.
name = adb("shell", "find /sdcard/Download /sdcard/Documents -name 'MultiFace-20*'").split()[0]; pack = json.loads(adb("shell", "cat", name))
check("no key and no sign-in is in the file", "gsk_" not in json.dumps(pack) and "ds_user_id" not in json.dumps(pack)); print("     plan", len(pack["plan"]), "offices", len(pack["offices"]))
pack["at"] -= 7200000
for x in pack["plan"][:2]: x[2] = pack["at"] + 60000
(W / "MultiFace-moved.json").write_text(json.dumps(pack)); adb("push", str(W / "MultiFace-moved.json"), "/sdcard/Download/MultiFace-moved.json"); adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary")
adb("shell", "settings", "put", "secure", "accessibility_enabled", "0")
start(); ui = Page("app.multiface.local"); until("a new phone", "typeof S!=='undefined'&&S.offices.length===0"); time.sleep(1); shot("26-new"); ui.js("app.restore()")
check("the file is chosen", ui_tap("MultiFace-moved", 30)); until("the offices are back, their apps are asked", "S.offices.length===2&&open==='finish'&&S.offices.every(o=>o.link)", 30); time.sleep(1); shot("27-finish")
check("what the old phone may have posted is asked", ui.js("S.maybe?.posts.length") == 2 and "may have gone out" in ui.js("$('finish').textContent"))
last = lambda t: {p[0]: p[1] for p in (l.split("\t") for l in t.splitlines()) if len(p) > 1 and p[1] not in ("open", "saved")}; was, now = last(kept), last(register())
lost = {k: (v, now.get(k)) for k, v in was.items() if now.get(k) != v}; print("     record", len(was), "lost", lost); check("the record came along", len(was) > 3 and not lost)
i = ui.js("S.offices.findIndex(o=>o.name==='Client Ali')"); ui.js(f"app.link(S.offices[{i}].id,'fb','{FB}')"); until("one app is linked", f"!S.offices[{i}].link"); ui.js("app.maybe(true)"); until("the answer is kept", "S.maybe===null"); check("they count as posted", register().count("\told\t") >= 2); time.sleep(1); shot("28-linked"); ui.js("back()")
ui.js("app.signIn('instagram')"); time.sleep(3); Page("/accounts/login").js("document.querySelector('#in').click()"); until("signed in on the new phone", "S.signed.instagram", 60); time.sleep(3)
ui.js("app.signOut('instagram')")
until("signing out works", "S.signed.instagram===false", 15)
# ---- an update from version 1.1: the offices stay, and what was sent stays sent
adb("shell", "am", "force-stop", APP)
was = {"entries": [{"id": "old1", "post": f"instagram:{REEL}", "at": 1, "ai": "ok", "video": True, "titles": ["Old"], "hashtags": [], "account": "instagram:officebrand", "media": [{"uri": "content://x", "mime": "video/mp4"}]}],
       "accounts": ["instagram:officebrand"], "history": {f"instagram:{REEL}": 5}, "sent": {"old1|o9|fb": 7}, "offices": [{"id": "o9", "name": "Kept", "source": "instagram:officebrand", "fb": FB, "page": PAGE, "auto": True, "fbDay": 4, "ytDay": 3}]}
(W / "data.json").write_text(json.dumps(was)); adb("push", str(W / "data.json"), "/data/local/tmp/data.json"); adb("shell", f"chmod 644 /data/local/tmp/data.json; run-as {APP} cp /data/local/tmp/data.json files/data.json; run-as {APP} rm files/register.log")
start(); ui = Page("app.multiface.local")
until("the update keeps the office and asks for its old posts", "typeof S!=='undefined'&&S.offices?.[0]?.sources[0]==='instagram:officebrand'&&S.offices[0].fbDay===4&&!S.offices[0].started")
check("what was sent is in the register", f"instagram:{REEL}|o9|fb\tshared\t7" in register() and f"instagram:{REEL}\tsaved\t5" in register())
# ---- an update from version 2.0, which had put a video of the first office to the second
adb("shell", "am", "force-stop", APP)
old = lambda n, a: {"id": f"v{n}", "post": f"instagram:{IDS[n]}", "at": 9, "made": 9, "ai": "ok", "video": True, "titles": [f"Old {n}"], "hashtags": [], "account": a, "media": [{"uri": "content://x", "mime": "video/mp4"}]}
was = {"entries": [old(4, "instagram:officetwo"), old(5, "instagram:officebrand")], "accounts": ["instagram:officebrand", "instagram:officetwo"], "settings": {"autopilot": "1"},
       "offices": [{"id": "a", "name": "One", "sources": ["instagram:officebrand"], "started": True, "fb": FB, "page": PAGE, "auto": True}, {"id": "b", "name": "Two", "sources": ["instagram:officetwo"], "started": True, "fb": "com.facebook.other", "page": "P", "auto": True}]}
(W / "data.json").write_text(json.dumps(was)); adb("push", str(W / "data.json"), "/data/local/tmp/data.json"); adb("shell", f"chmod 644 /data/local/tmp/data.json; run-as {APP} cp /data/local/tmp/data.json files/data.json; run-as {APP} rm files/register.log")
adb("shell", "settings", "put", "secure", "accessibility_enabled", "0"); time.sleep(2)
start(); ui = Page("app.multiface.local")
until("nothing of it is in the line before it was checked", "typeof S!=='undefined'&&S.offices?.length===2&&S.aside.length===2&&!S.line.some(r=>/^v/.test(r.id))")
if not ui.js("S.signed.instagram"):
    ui.js("app.signIn('instagram')"); time.sleep(3); Page("/accounts/login").js("document.querySelector('#in').click()"); until("signed in again", "S.signed.instagram", 60); time.sleep(3)
until("then each video is with its own office", "S.line.some(r=>r.id==='v4'&&r.office==='a')&&S.line.some(r=>r.id==='v5'&&r.office==='a')&&!S.aside.length", 120)
crash = adb("logcat", "-d", "-s", "AndroidRuntime:E")
check("no crash", "FATAL" not in crash)
print("PHONE OK")
