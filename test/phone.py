"""The whole app on a real Android (emulator), against small copies of the sites.

Usage: python3 test/phone.py <debug apk> <screenshot folder>
Needs adb with one device, ffmpeg, ffprobe and `pip install websocket-client`.
"""

import re, http.server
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


def dash():
    rep = lambda kind, codec, size, name: f'<AdaptationSet><Representation mimeType="{kind}" codecs="{codec}" bandwidth="9" {size}><BaseURL>{HOST}:8101/f/{name}</BaseURL></Representation></AdaptationSet>'
    return ('<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period>'
            + rep("video/mp4", "avc1.640028", 'width="1080" height="1920"', "v1080.mp4") + rep("audio/mp4", "mp4a.40.2", "", "sound.mp4") + "</Period></MPD>")


def ig(code):
    video = {"video_versions": [{"width": 480, "height": 854, "url": f"{HOST}:8101/f/small.mp4"}, {"width": 720, "height": 1280, "url": f"{HOST}:8101/f/ready.mp4"}]}
    photo = {"image_versions2": {"candidates": [{"width": 320, "height": 568, "url": f"{HOST}:8101/f/small.jpg"}, {"width": 1080, "height": 1920, "url": f"{HOST}:8101/f/photo.jpg"}]}}
    p = {"code": code, "user": {"username": "OfficeBrand"}, "caption": {"text": CAPTION}}
    return p | ({"carousel_media": [photo, video, photo]} if code == ALBUM else video | {"video_dash_manifest": dash()})


def tt():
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
            return self.out(json.dumps({"data": [{"id": "whisper-large-v3"}, {"id": "openai/gpt-oss-120b"}]}), "application/json")
        if port == 8102:
            if path == "/ZSabc12/":
                return self.out("", code=302, Location=f"/@officebrand/video/{TOK}")
            return self.out(tt() if TOK in path else "TikTok")
        if path == "/accounts/login/":
            return self.out('<h1 id="h">Sign in</h1><button id="in" style="font-size:40px" onclick="document.cookie=\'ds_user_id=5;path=/\';location=\'/\'">Log in</button>')
        if path.startswith("/api/v1/media/"):
            return self.out("{}", "application/json", 403)
        code = path.split("/")[2] if path.count("/") > 1 else ""
        if code in (REEL, ALBUM) and "ds_user_id" in cookie:
            return self.out(f'<body><h1>Reel</h1><script type="application/json">{json.dumps({"a": [1, {"b": ig(code)}]})}</script>')
        self.out("<body><h1>Instagram</h1>")

    def do_POST(self):
        ask = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        assert ask["model"] == "openai/gpt-oss-120b" and "@someone" not in ask["messages"][0]["content"]
        v = {"titles": ["Turkey Scholarship 2027", "Study Free in Turkey", "Apply for Turkey 2027"], "description": "All costs are paid.", "hashtags": ["#scholarship", "turkey"]}
        self.out(json.dumps({"choices": [{"message": {"content": json.dumps(v)}}]}), "application/json")


class Page:
    """One of the app's two web pages, through Chrome's own debugging."""

    def __init__(self, part):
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
            # The app is gone: the phone's log says who ended it.
            time.sleep(2)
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
        print(adb("logcat", "-d", "-s", "MultiFaceSave:*", "AndroidRuntime:*", "chromium:*")[-6000:])
        print(ui.js("JSON.stringify(S)"), seen[-15:])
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
    out = adb("shell", "find /sdcard/Movies/MultiFace /sdcard/Pictures/MultiFace -type f 2>/dev/null || true").split()
    return sorted(out)


def gallery_file(path, size=None):
    f = W / "pulled"
    adb("pull", path, str(f))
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
for port in (8101, 8102, 8103):
    threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", port), Site).serve_forever, daemon=True).start()
subprocess.run(["adb", "uninstall", APP], capture_output=True)
# Play services updates itself on a fresh phone, and Android then ends every
# app whose web page used its fonts.
adb("shell", "pm", "disable-user", "--user", "0", "com.google.android.gms")
adb("install", "-g", APK)
adb("logcat", "-c")
start()
ui = Page("app.multiface.local")
until("the first screen is there", "document.querySelector('.empty h1')?.offsetHeight>0")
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
until("Groq's three titles are there", "S.entries[0].ai==='ok'&&S.entries[0].titles.length===3")
files = saved()
check("one file in the Gallery", len(files) == 1 and files[0].endswith(".mp4"))
f = gallery_file(files[0], (1080, 1920))
same_picture("the 1080p picture is untouched", f, W / "full.mp4")
ui.js("document.querySelector('.tile').click()")
time.sleep(1.5)
shot("5-post")
ui.js("document.querySelector('.copy').click();back()")

ui.js(f"app.copy('Dekho https://www.instagram.com/p/{REEL}/')")
time.sleep(0.5)
ui.js("app.paste()")
until("the arrow takes the copied link and reminds of the first download", state("duplicate"))
time.sleep(0.5)
shot("6-reminder")
ui.js("app.drop(S.jobs[0].no)")

adb("shell", "am", "start", "-W", "-a", "android.intent.action.SEND", "-t", "text/plain", "-n", f"{APP}/.MainActivity", "--es", "android.intent.extra.TEXT", f"https://www.instagram.com/p/{ALBUM}/")
until("a post shared from Instagram with 3 files is saved", "S.entries.length===2&&S.entries[0].media.length===3", 90)
files = saved()
check("photos and the video are in the Gallery", len(files) == 4 and sum(x.endswith(".jpg") for x in files) == 2)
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

# ---- posting by itself, against a copy of Facebook's screens
FB, PAGE = "com.facebook.katanb", "Viral V Video"
def log(tag): return subprocess.run(["adb", "logcat", "-d", "-v", "raw", "-s", f"{tag}:I"], capture_output=True, text=True).stdout
def shared_(): return log("FaceCopy").count("SHARED")
def mode(m):
    subprocess.run(["adb", "shell", "am", "force-stop", FB]); adb("shell", "am", "start", "-W", "-n", f"{FB}/.Post", "--es", "mode", m); time.sleep(1); adb("logcat", "-c")
    adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity"); time.sleep(1)
adb("install", APK.replace("debug/", "").rsplit("/", 1)[0] + "/face-copy.apk")
ui.js("tab('board')"); time.sleep(0.7); shot("9-board-empty")
ui.js("edit('')"); time.sleep(1)
check("the Facebook copy is in the list", FB in ui.js("$('d-fb').innerHTML"))
office = {"name": "Client Ali", "source": "tiktok:officebrand", "yt": "", "fb": FB, "page": PAGE, "kids": "", "auto": False, "fbDay": 1, "ytDay": 3}
ui.js(f"draft={json.dumps(office)};account()"); time.sleep(0.7); shot("10-account")
ui.js("app.saveOffice(JSON.stringify(draft))")
until("an account is kept and its page closes", "S.offices.length===1&&open===''")
twin = dict(office, name="Second", auto=False)
ui.js(f"app.saveOffice({json.dumps(json.dumps(twin))})")
until("the same Facebook app is not given to a second account", "document.querySelector('#toast').textContent.includes('already belongs')&&S.offices.length===1")
ui.js(f"app.saveOffice({json.dumps(json.dumps(dict(twin, fb='com.facebook.other', page='Other', source='instagram:officebrand')))})")
until("a second account can be added", "S.offices.length===2")
adb("shell", "settings", "put", "secure", "enabled_accessibility_services", f"{APP}/{APP}.Poster"); adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
adb("shell", "locksettings", "set-disabled", "true")
until("the helper is on", "S.helper===true", 40)
ui.js("tab('phone')"); time.sleep(1); shot("11-phone"); print("     ", ui.js("app.phone()"))
ui.js("tab('accounts')"); time.sleep(0.7); shot("12-accounts")
check("nothing was posted while it was off", shared_() == 0)
def change(**k): ui.js("(()=>{const o=copyOf(S.offices[0].id);Object.assign(o," + json.dumps(k) + ");app.saveOffice(JSON.stringify(o))})()")
last = "S.sends.filter(s=>s.end).slice(-1)[0]"
mode("wrongpage"); change(auto=True)
until("turned on it posts by itself, and a wrong Page stops the account", "!!S.offices[0].fbHold", 120)
check("nothing went to the wrong Page", shared_() == 0)
ui.js("tab('board')"); time.sleep(1); shot("13-stopped")
mode("ok"); ui.js("app.release(S.offices[0].id,'fb')")
until("after 'go on' it posts without a hand", f"{last}?.state==='shared'", 150)
o = log("FaceCopy"); check("once, with the title and the video", o.count("SHARED") == 1 and re.search(r"video [1-9]\d{3}", o) and "caption " in o); print("     ", re.findall("caption.*", o)[:1])
time.sleep(2); shot("14-board")
check("one in 24 hours was wanted: the next is tomorrow", ui.js("S.plan[S.offices[0].id].fb.next>Date.now()+20*36e5"))
check("a video that was sent is not offered again", ui.js("S.plan[S.offices[0].id].fb.left===0"))
change(fbDay=9); ui.js("setIt('gap','5')"); time.sleep(25)
check("without a new video nothing is posted twice", shared_() == 1)
ui.js("post=S.entries.find(e=>e.account==='tiktok:officebrand').id;post_(S.offices[0].id,'fb')")
until("by hand it asks before a second time", "document.querySelector('#ask').open&&document.querySelector('#ask').textContent.includes('already sent')")
ui.js("ask.close();app.pause(true)"); until("paused", "S.paused===true")
ui.js("app.post(post,S.offices[0].id,'fb',true)"); time.sleep(20)
check("paused: it waits", shared_() == 1 and ui.js("S.sends.some(s=>s.state==='waiting')"))
ui.js("setIt('awake','1')"); time.sleep(1)
adb("root"); time.sleep(5); adb("wait-for-device")
adb("shell", "kill", "-9", adb("shell", "pidof", APP).strip()); time.sleep(12)
start(); ui = Page("app.multiface.local"); until("ended and opened again: still paused, still in line", "typeof S!=='undefined'&&S.paused===true&&S.helper===true&&S.sends.some(s=>s.state==='waiting')", 60)
ui.js("app.pause(false)")
until("resumed: it is posted", "S.sends.every(s=>s.state!=='waiting'&&s.state!=='running')", 150)
check("exactly one more", shared_() == 2)
adb("shell", "settings", "put", "system", "screen_off_timeout", "15000"); time.sleep(25)
check("the screen stays on", "mWakefulness=Awake" in adb("shell", "dumpsys", "power"))
ui.js("touched=0"); time.sleep(6); check("and goes black", ui.js("night()===true")); shot("15-night"); ui.js("wake()")
change(auto=False); time.sleep(1)

ui.js("app.delete(S.entries[0].id,true)")
until("a post can be deleted", "S.entries.length===2")
check("also from the Gallery", len(saved()) == 4)
ui.js("app.signOut('instagram')")
until("signing out works", "S.signed.instagram===false", 15)
data = adb("shell", "run-as", APP, "cat", "files/data.json")
check("the Groq key is not readable in the app's file", "gsk_check" not in data)
crash = adb("logcat", "-d", "-s", "AndroidRuntime:E")
check("no crash", "FATAL" not in crash)
print("PHONE OK")
