"""Everything inside the app on a real Android: three offices with their own closed
profiles, two at work at the same time, each video to its sites one by one, with the
screen off, over a kill and a restart of the phone, and moved with a locked backup.

Usage: python3 test/inside.py <debug apk> <screenshot folder>
"""
import http.server, json, re, socket, subprocess, sys, threading, time, urllib.parse, urllib.request
from pathlib import Path
import websocket
APK, SHOTS = sys.argv[1], Path(sys.argv[2]); SHOTS.mkdir(parents=True, exist_ok=True)
APP, HOST, SITE = "com.naimat.multiface.save", "http://10.0.2.2", Path(__file__).parent / "site"
CAP = "Zeile zwei mit äöü"
def sh(*a): return subprocess.run(["adb", *a], capture_output=True, text=True).stdout
def me(*a): return sh("shell", "run-as", APP, *a)
done, who, busy, bad, most = [], [], {}, set(), [0]
SHIM = """<script>window.done=(to,text)=>fetch("/done",{method:"POST",body:JSON.stringify({to,text,who:document.cookie.match(/who=(\\w+)/)[1]})});</script>"""
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, b, kind="text/html; charset=utf-8", code=200, **h):
        b = b.encode() if isinstance(b, str) else b
        self.send_response(code); self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(b)))
        for k, v in h.items(): self.send_header(k.replace("_", "-"), v)
        self.end_headers(); self.wfile.write(b)
    def me(self): return (re.findall(r"who=(\w+)", self.headers.get("Cookie") or "") or [""])[0]
    def do_GET(self):
        p = self.path.split("?")[0]
        if p.endswith(".js"): return self.out((SITE / p[1:]).read_bytes(), "text/javascript")
        if p in ("/", "/login"):
            w = self.me()
            if not w: w = "w%d" % len(who); who.append(w)
            self.send_response(200)
            for c in (f"who={w}", "c_user=1", "SAPISID=1", "sessionid=1"): self.send_header("Set-Cookie", c + "; Path=/; Max-Age=999999")
            self.send_header("Content-Type", "text/html"); self.end_headers(); self.wfile.write(f"<h1>Signed in as {w}</h1><p>{self.headers['User-Agent']}".encode()); return
        busy[self.me()] = time.time(); n = sum(time.time() - t < 6 for t in busy.values()); most[0] = max(most[0], n)
        if p == "/yt":
            m = "limit" if self.me() in bad else "good"
            t = (SITE / "yt.html").read_text(encoding="utf-8").replace('(new URLSearchParams(location.search).get("m")||"good")', f'"{m}"')
            return self.out(t.replace("<body>", "<body>" + SHIM))
        if p == "/reels/create/": return self.out(f"<!doctype html><title>f</title><body>{SHIM}<div id=r></div><script src=/fb.js></script>")
        if p == "/tiktokstudio/upload": return self.out(f"<!doctype html><title>t</title><body>{SHIM}<div id=r></div><script src=/tt.js></script>")
        self.out("", code=404)
    def do_POST(self):
        b = json.loads(self.rfile.read(int(self.headers["Content-Length"]))); b.setdefault("who", self.me()); b.setdefault("to", "yt"); b.setdefault("text", b.get("title", "") + "\n" + b.get("description", "")); b["t"] = time.time(); done.append(b); print("     posted", b["who"], b["to"], b["text"].split("\n")[0], flush=True); self.out("{}")
for port in (8104,): threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever, daemon=True).start()
def tube(a, b):
    try:
        while d := a.recv(65536): b.sendall(d)
    except OSError: pass
    for x in (a, b): x.close()
def door():
    s = socket.create_server(("", 8881))
    while True:
        c, _ = s.accept()
        def one(c=c):
            try:
                h = c.recv(4096).split()[1].decode().rsplit(":", 1); o = socket.create_connection((h[0], int(h[1])), 15); c.sendall(b"HTTP/1.1 200 OK\r\n\r\n"); threading.Thread(target=tube, args=(c, o), daemon=True).start(); tube(o, c)
            except (OSError, IndexError): c.close()
        threading.Thread(target=one, daemon=True).start()
threading.Thread(target=door, daemon=True).start()
class Page:
    def __init__(self):
        for _ in range(90):
            try:
                sh("forward", "tcp:9333", "localabstract:webview_devtools_remote_" + sh("shell", "pidof", APP).split()[0])
                for t in json.load(urllib.request.urlopen("http://127.0.0.1:9333/json", timeout=5)):
                    if "app.multiface.local" in t["url"]: self.ws = websocket.create_connection(t["webSocketDebuggerUrl"], suppress_origin=True, timeout=30); return
            except (OSError, ValueError, IndexError): pass
            time.sleep(1)
        check("the app's page is there", False)
    def js(self, code, again=True):
        try:
            self.ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": code, "returnByValue": True, "userGesture": True}}))
            while True:
                m = json.loads(self.ws.recv())
                if m.get("id") == 1:
                    if "exceptionDetails" in m["result"]: print("JS", code[:200], m["result"]["exceptionDetails"]["exception"].get("description", "")[:300]); raise SystemExit(1)
                    return m["result"]["result"].get("value")
        except (websocket.WebSocketException, OSError):
            if not again: raise
            self.__init__(); time.sleep(2); return self.js(code, False)
ui = None
def calm():
    if "Not Responding" in sh("shell", "dumpsys", "window"): sh("shell", "am", "force-stop", "com.google.android.apps.nexuslauncher"); time.sleep(3)
def shot(n): calm(); (SHOTS / f"i-{n}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def check(what, good, more=""):
    print("ok  " if good else "FAIL", what, more, flush=True)
    if not good:
        shot("failed"); print(re.sub(r".*(SessionStore|Network request|settings.services|MozAfterPaint).*\n", "", sh("logcat", "-d", "-s", "Office:*", "MultiFacePost:*", "MultiFaceSave:*", "AndroidRuntime:E", "GeckoConsole:E")).replace("MozAfterPaint", "")[-9000:]); print(done[-9:], who)
        if ui: print(ui.js("JSON.stringify([S.offices,S.runs,S.work,S.line.slice(0,5),S.done.slice(0,6),S.person,S.paused,S.auto,S.online])", False)[:5000])
        raise SystemExit(1)
def until(what, f, secs=60):
    end = time.time() + secs; r = None
    while time.time() < end:
        if (r := f() if callable(f) else ui.js(f)): check(what, True); return r
        time.sleep(0.7)
    check(what, False)
def start(*more):
    global ui
    sh("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity", "--es", "check", HOST, *more); ui = Page()
    until("the app is open", "typeof S!=='undefined'&&!!S.entries&&!!S.work.want", 60)
time.sleep(30); sh("shell", "pm", "disable-user", "--user", "0", "com.google.android.gms"); sh("shell", "settings", "put", "global", "hide_error_dialogs", "1"); sh("shell", "locksettings", "set-disabled", "true")
sh("install", "-r", "-g", APK); sh("logcat", "-G", "8M"); now = int(time.time() * 1000)
# Three offices as they stand after version 2.2, with two videos each; two of them still wait for their sign-in.
subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=540x960:d=3", "-f", "lavfi", "-i", "sine=d=3", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "office.mp4"], check=True)
def office(i, name, **k): return dict(id=i, name=name, sources=[], fb="", yt="", tt="", page="Casa Verde", kids="no", tail="", auto=True, started=True, inDay=2, when=7, room=dict(net="phone")) | k
def video(n, o): return dict(id=f"v{n}", post=f"phone:v{n}", account=f"phone:{o}", made=now - n * 60000, at=now, bytes=9, video=True, thumb=False, titles=[f"Clip {n} one", f"Clip {n} two", f"Clip {n} three"], description=CAP, hashtags=["#licht"], caption="", ai="ok", media=[dict(uri="content://com.naimat.multiface.save.files/office.mp4", mime="video/mp4")])
data = dict(made=220, offices=[office("o1", "Nordlicht Haus"), office("o2", "Casa Verde"), office("o3", "Fjord Living", page="Somebody Else")], entries=[video(1, "o1"), video(2, "o2"), video(3, "o3"), video(4, "o1"), video(5, "o2")], settings=dict(asleep="1", gap="1", work="2", keep="7"))
Path("data.json").write_text(json.dumps(data)); me("mkdir", "-p", "files/videos")
for f, to in ("data.json", "files/data.json"), ("office.mp4", "files/videos/office.mp4"): sh("push", f, "/data/local/tmp/" + f); sh("shell", f"chmod 644 /data/local/tmp/{f}; run-as {APP} cp /data/local/tmp/{f} {to}")
start(); check("the three offices are there", ui.js("S.offices.length===3")); time.sleep(1); shot("1-home")
ui.js("tab('offices')"); time.sleep(1); shot("2-offices"); ui.js("brand('o1')"); time.sleep(1); shot("3-office")
for i, o in enumerate(("o1", "o2", "o3")):
    ui.js(f"app.browse('{o}','fb','')"); until(f"{o} opens as its own browser", lambda: len(who) == i + 1, 90); time.sleep(4)
    if not i:
        shot("4-browser"); check("a person is in it: the autopilot stays out", ui.js("S.person==='o1'"))
    calm(); sh("shell", "input", "keyevent", "4"); until("it is signed in, inside", f"!!S.offices[{i}].signed?.fb&&S.offices[{i}].fb==='in'&&S.offices[{i}].tt==='in'&&!S.person", 30)
check("each office is somebody else to the site", len(set(who)) == 3, str(who))
bad.add("w1"); ui.js("tab('home');show('work')"); time.sleep(1); shot("5-work"); ui.js("tab('home');setIt('autopilot','1')")
until("two offices work at the same time", "S.runs.length===2", 60); ui.js("tab('home')"); time.sleep(5); shot("6-running"); ui.js("tab('line')"); time.sleep(1); shot("7-line")
sh("shell", "input", "keyevent", "KEYCODE_SLEEP"); t0 = time.time(); time.sleep(3); check("the screen is off", "mWakefulness=Awake" not in sh("shell", "dumpsys", "power"))
got = lambda w: [d["to"] for d in done if d["who"] == w]
until("with the screen off: one office takes its video to all three sites", lambda: got("w0")[:3] == ["fb", "yt", "tt"], 300)
until("YouTube refused in the second office: the video goes on to TikTok", lambda: got("w1")[:2] == ["fb", "tt"], 300)
until("the third one is held at Facebook, for the Page is another one, and goes on", lambda: got("w2")[:2] == ["yt", "tt"], 300)
check("the screen was off all the time", "mWakefulness=Awake" not in sh("shell", "dumpsys", "power")); sh("shell", "input", "keyevent", "KEYCODE_WAKEUP"); time.sleep(3)
check(f"never more than two offices at once: {most[0]}", most[0] <= 2)
texts = {(d["who"], d["to"]): d["text"] for d in done}; check("each site gets words of its own, whole", texts["w0", "fb"].startswith("Clip 1 one\n") and texts["w0", "yt"].startswith("Clip 1 two\n") and texts["w0", "tt"].startswith("Clip 1 three\n") and all(CAP in t and "#licht" in t for t in texts.values()), str(texts)[:600])
until("the app knows it all", "S.runs.length===0&&S.offices[2].fbNow.kind==='page'&&S.done.filter(s=>s.state==='shared').length>=7", 60)
ui.js("tab('home')"); time.sleep(1.5); shot("8-after"); ui.js("show('needs')"); time.sleep(1); shot("9-needs"); ui.js("back()")
check("no video went twice", len({(d["who"], d["to"], d["text"]) for d in done}) == len(done))
check("the next one keeps its distance", len([1 for d in done if d["who"] == "w0"]) == 3 and ui.js("S.line.some(r=>r.office==='o1'&&r.at>Date.now()+18e5)"), ui.js("JSON.stringify(S.line.map(r=>[r.office,r.to,Math.round((r.at-Date.now())/6e4)]))"))
# Killed in the middle: what was not pressed goes again, once.
n = len(done); ui.js("app.post('v5','o2','fb',false);app.post('v4','o1','fb',false)"); until("a member's Post now does not wait", "S.runs.length===2", 60); time.sleep(6)
sh("root"); time.sleep(4); sh("wait-for-device"); [sh("shell", "kill", "-9", p) for p in sh("shell", f"pidof {APP} {APP}:web").split()]; time.sleep(6); start()
until("after a kill nothing is running that is not there", "S.runs.length===0||S.runs.every(r=>r.text)", 30); time.sleep(3)
said = ui.js("JSON.stringify(S.offices.map(o=>[o.name,o.fbNow]))"); print("     ", said, len(done) - n)
ui.js("app.post('v5','o2','fb',true)"); until("and it goes again on a press", lambda: any(d["who"] == "w1" and d["text"].startswith("Clip 5") for d in done[n:]), 200)
# A new office through the page itself, with a proxy of its own.
ui.js("adding();N.name='Austria Client';SHEETS.add();$('n-line').value='10.0.2.2:9:a:b';testLine()"); until("a dead proxy is told", "N.got&&!N.got.ok&&$('add').textContent.includes('It does not work')", 60)
ui.js("$('n-line').value='10.0.2.2:8881:client:secretword';testLine()"); until("a good one says its country and address", "N.got?.ok&&!!N.got.ip&&N.got.country.length===2", 60); time.sleep(1); shot("14-add")
check("its password never comes back to the page", "secretword" not in ui.js("JSON.stringify([S,N.got])")); ui.js("made()"); until("the office is made", "S.offices.length===4&&open==='brand'", 20); time.sleep(1.5); shot("15-made")
check("nothing posts before it is started, and its proxy is not on the screen", ui.js("!S.offices[3].auto&&!('proxy' in S.offices[3].room)&&S.offices[3].room.net==='proxy'")); check("sealed in the file too", "secretword" not in me("cat", "files/data.json", "files/rooms.json"))
ui.js("adding();N.name='Twin';SHEETS.add();$('n-line').value='10.0.2.2:8881:client:secretword';testLine()"); until("a second office with the same proxy is warned", "N.got?.used==='Austria Client'", 60); ui.js("back();tab('home')")
# The locked backup, and a phone that knows nothing.
ui.js("app.lock('correct horse',false)"); until("a locked backup is saved", "JSON.parse(app.vault()).at>0", 90); ui.js("show('vault')"); time.sleep(1); shot("10-backup")
f = sh("shell", "ls /sdcard/Download/MultiFace/*.mfb").split()[-1]; sh("pull", f, "backup.mfb"); raw = Path("backup.mfb").read_bytes(); check(f"{len(raw)} bytes, and nothing can be read in it", raw.startswith(b"MULTIFACE3") and b"c_user" not in raw and b"Casa" not in raw)
sh("uninstall", APP); sh("install", "-r", "-g", APK); sh("push", "backup.mfb", "/data/local/tmp/backup.mfb"); sh("shell", f"chmod 644 /data/local/tmp/backup.mfb; run-as {APP} mkdir files; run-as {APP} cp /data/local/tmp/backup.mfb files/backup.mfb")
start("--es", "backup", "backup.mfb"); check("the new phone knows nothing", ui.js("S.offices.length===0")); ui.js("app.unlock('wrong word')"); until("a wrong password opens nothing", "$('ask').open&&$('ask').textContent.includes('does not open')", 30)
ui.js("app.unlock('correct horse')"); until("the offices are back", "S.offices.length===4", 40); until("and signed in, without a password", "S.offices.slice(0,3).every(o=>o.signed?.fb&&o.signed?.tt)", 90); time.sleep(1); shot("11-welcome"); r = [x for x in json.loads(me("cat", "files/rooms.json")) if x["net"] == "proxy"]; check("the proxy came along, sealed anew", len(r) == 1 and len(r[0]["proxy"]) > 40 and r[0]["country"] != "" and "secretword" not in me("cat", "files/data.json", "files/rooms.json"), str([(x["name"], len(x["proxy"]), x["country"]) for x in r]))
until("and the engine still holds its door", lambda: ui.js("app.proxy('10.0.2.2:8881:client:secretword','');1") and (time.sleep(12) or ui.js("N.got?.used") == "Austria Client"), 60)
ui.js("tab('home');app.browse('o1','fb','')"); time.sleep(12); shot("12-browser"); check("the site still knows it", len(set(who)) == 3, str(who)); sh("shell", "input", "keyevent", "4"); time.sleep(2)
# The phone goes off and on.
if sh("shell", "getprop", "ro.build.version.sdk").strip() == "31":
    ui.js("setIt('autopilot','1')"); time.sleep(8); sh("shell", "sync"); sh("reboot"); time.sleep(25); sh("wait-for-device")
    for _ in range(90):
        if sh("shell", "getprop", "sys.boot_completed").strip() == "1": break
        time.sleep(2)
    ui, t = None, time.time(); until("after a restart of the phone it works by itself, and nobody opened it", lambda: "WorkService" in sh("shell", "dumpsys", "activity", "services", APP), 240); print(f"      {time.time() - t:.0f} seconds after Android was up")
    start(); until("and says so", "!!S.boot?.ready", 20); ui.js("show('boot')"); time.sleep(1); shot("13-restart")
log = sh("logcat", "-d", "-s", "AndroidRuntime:E"); check("no crash", APP not in log, log[-1500:] if APP in log else "")
print("PHONE OK")
