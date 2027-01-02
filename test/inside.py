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
done, who, busy, bad, most, answers, hidden, drafts, rows, chat, start_, files, hearts, looked, tubes = [], [], {}, set(), [0], [], set(), set(), {}, [], [], [], [], [], []
COMMENTS = [dict(who="Mia K.", when="2h", text="So schön! 😍", video="Clip 1 one", tips=["Danke dir!! 😁", "Freut mich so sehr, dass es dir gefällt und du dabei bist"]), dict(who="tom.build", when="3 d", text="How wide is the shower?", video="Clip 1 one", tips=["Thank you!!"]), dict(who="Earn Now", when="1h", text="Make money https://x.example", video="Clip 1 one")]
FOLDER = {"ROOTROOTROOT": [("FILE00000001", "look.jpg", 0), ("DIR000000001", "Album", 1), ("FILE00000003", "notes.pdf", 0)], "DIR000000001": [("FILE00000004", "1.jpg", 0), ("FILE00000005", "2.jpg", 0), ("FILE00000006", "words.txt", 0)]}
def folder(i): return "<title>December - Google Drive</title><body>" + "".join(f'<div class="flip-entry" id="entry-{a}"><a href="https://drive.google.com/{"drive/folders" if c else "file/d"}/{a}{"" if c else "/view"}"><div class="flip-entry-title">{b}</div></a></div>' for a, b, c in FOLDER.get(i, []))
SHIM = """<script>window.done=(to,text,names)=>fetch("/done",{method:"POST",body:JSON.stringify({to,text,names,who:document.cookie.match(/who=(\\w+)/)[1]})});</script>"""
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, b, kind="text/html; charset=utf-8", code=200, **h):
        b = b.encode() if isinstance(b, str) else b
        self.send_response(code); self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(b)))
        for k, v in h.items(): self.send_header(k.replace("_", "-"), v)
        self.end_headers(); self.wfile.write(b)
    def me(self): return (re.findall(r"who=(\w+)", self.headers.get("Cookie") or "") or [""])[0]
    def do_GET(self):
        p, q = (self.path + "?").split("?")[:2]
        if p == "/posts":
            to = q[3:]; own = [(n, d) for n, d in enumerate(done) if d["who"] == self.me() and d["to"] == to and (d["who"], to) not in hidden]
            return self.out(json.dumps([dict(id="AAAAAAAAA%02d" % n, link=f"/reel/{1000 + n}/" if to == "fb" else f"/@casa/video/77123456789{n:02d}", text=d["text"].split("\n")[0] if to == "yt" else d["text"], vis="Draft" if (d["who"], to) in drafts else "Public") for n, d in own] + [dict(id="ZZZZZZZZZZZ", link="/reel/999/" if to == "fb" else "/@casa/video/7712345678999", text="An older one")]), "application/json")
        if p == "/comments": return self.out(json.dumps(COMMENTS), "application/json")
        if p == "/results":
            looked.append(urllib.parse.unquote_plus(q[len("search_query="):]))
            data = dict(contents=[dict(videoRenderer=dict(videoId="YYYYYYYYY%02d" % n, title=dict(runs=[dict(text=t)]), lengthText=dict(simpleText=l), ownerText=dict(runs=[dict(text=w)]))) for n, (t, l, w) in enumerate(tubes)] + [dict(shortsLockupViewModel=dict(onTap=dict(innertubeCommand=dict(reelWatchEndpoint=dict(videoId="SSSSSSSSSSS"))), overlayMetadata=dict(primaryText=dict(content="Clip of somebody else"))))])
            return self.out(f"<!doctype html><title>YouTube</title><body><script>var ytInitialData = {json.dumps(data)};</script>Results")
        if p == "/embeddedfolderview": return self.out(folder(q[3:15]))
        if p == "/uc": return self.out("Words of the client\n\n#sommer", "text/plain; charset=utf-8")
        if p == "/download": return self.out(Path("p%s.jpg" % re.findall(r"FILE0000000(\d)", q)[0]).read_bytes(), "image/jpeg", Content_Disposition="attachment; filename=x.jpg")
        if p.startswith("/videos/") or p.startswith("/comments/"): return self.out((SITE / "lists.html").read_bytes())
        if p.startswith("/me") or p.startswith("/professional_dashboard/"): return self.out(f"<!doctype html><title>f</title><body>{SHIM}<div id=r></div><script src=/fb.js></script>")
        if p in ("/tiktokstudio/content", "/tiktokstudio/comment"): return self.out(f"<!doctype html><title>t</title><body>{SHIM}<div id=r></div><script src=/tt.js></script>")
        if p.endswith(".js"): return self.out((SITE / p[1:]).read_bytes(), "text/javascript")
        if p in ("/", "/login"):
            w = self.me()
            if not w: w = "w%d" % len(who); who.append(w)
            self.send_response(200)
            for c in (f"who={w}", "c_user=1", "SAPISID=1", "sessionid=1"): self.send_header("Set-Cookie", c + "; Path=/; Max-Age=999999")
            self.send_header("Content-Type", "text/html"); self.end_headers(); self.wfile.write(f"<h1>Signed in as {w}</h1><p>{self.headers['User-Agent']}".encode()); return
        if p in ("/yt", "/reels/create/", "/tiktokstudio/upload"): busy[self.me()] = time.time()
        n = sum(time.time() - t < 6 for t in busy.values()); most[0] = max(most[0], n)
        if p == "/yt":
            m = "limit" if self.me() in bad else "claim" if self.me() == "w0" else "good"
            t = (SITE / "yt.html").read_text(encoding="utf-8").replace('(new URLSearchParams(location.search).get("m")||"good")', f'"{m}"')
            return self.out(t.replace("<body>", "<body>" + SHIM))
        if p == "/reels/create/": return self.out(f"<!doctype html><title>f</title><body>{SHIM}<div id=r></div><script src=/fb.js></script>")
        if p == "/tiktokstudio/upload": return self.out(f"<!doctype html><title>t</title><body>{SHIM}<div id=r></div><script src=/tt.js></script>")
        self.out("", code=404)
    def do_POST(self):
        b = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/heart": b["me"] = self.me(); hearts.append(b); return self.out("{}")
        if self.path == "/answer": b["me"] = self.me(); answers.append(b); return self.out("{}")
        b.setdefault("who", self.me()); b.setdefault("to", "yt"); b.setdefault("text", b.get("title", "") + "\n" + b.get("description", "")); b["t"] = time.time(); done.append(b); print("     posted", b["who"], b["to"], b["text"].split("\n")[0], flush=True); self.out("{}")
class Groq(H):
    def do_GET(self): self.out(json.dumps(dict(data=[dict(id="openai/gpt-oss-120b"), dict(id="qwen/qwen3.6-27b")])), "application/json")
    def do_POST(self):
        b = json.loads(self.rfile.read(int(self.headers["Content-Length"]))); said = b["messages"][0]["content"]; asked.append(b)
        t = said if isinstance(said, str) else said[0]["text"]
        r = dict(meaning="How wide is the shower?", person=False, replies=[dict(text="It is 90 cm wide.", english=""), dict(text="Glad you like it!", english=""), dict(text="Are you planning one too?", english="")]) if "to answer a comment" in t else dict(about="A bright picture with coloured bars.") if "is seen for certain" in t else dict(titles=["How does this light look on me", "A calm corner today", "Colours I love"], description="", hashtags=["#light"]) if "posted by its owner" in t else dict(titles=["One", "Two", "Three"], description="x", hashtags=[])
        self.out(json.dumps(dict(choices=[dict(message=dict(content=json.dumps(r)))])), "application/json")
asked = []
class Wire(H):
    """The script of the Sheet, as Google answers it: from another address. It also passes messages on to the bot."""
    def do_GET(self): self.out(json.dumps(self.server.said), "application/json") if self.path == "/echo" else self.out("", code=404)
    def do_POST(self):
        b = json.loads(self.rfile.read(int(self.headers["Content-Length"]))); r = dict(ok=True, version=3, posts=len(b.get("posts", [])))
        if "gram" in b:
            m, x = b["gram"]["method"], b["gram"]["body"]
            if m == "sendMessage": chat.append(x["text"])
            if m == "sendDocument": files.append((b["gram"]["file"], x["caption"]))
            r = dict(ok=True, gram=json.dumps(dict(ok=True, result=dict(username="mf_test_bot") if m == "getMe" else [dict(message=dict(chat=dict(id=77, first_name="Naimat")))] if m == "getUpdates" and start_ else [] if m == "getUpdates" else {})))
        for p in b.get("posts", []): rows[p["id"]] = p
        self.server.said = r; self.send_response(302); self.send_header("Location", "/echo"); self.send_header("Content-Length", "0"); self.end_headers()
threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 8105), Wire).serve_forever, daemon=True).start()
def button(text):
    """Presses a button that stands on the glass, found by its words."""
    for _ in range(12):
        sh("shell", "uiautomator", "dump", "/sdcard/ui.xml"); m = re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), sh("shell", "cat", "/sdcard/ui.xml"), re.I)
        if m: a = [int(x) for x in m.groups()]; sh("shell", "input", "tap", str((a[0] + a[2]) // 2), str((a[1] + a[3]) // 2)); return
        time.sleep(1)
    check("a button says " + text, False)
top = lambda: sh("shell", "dumpsys", "activity", "activities")
states = lambda: {(r["office"], r["site"], r["title"][:6]): r["state"] for r in rows.values()}
def code(ago):
    i, s = (int(time.time() * 1000) - ago - 1314220021721) << 23, ""
    while len(s) < 11: s, i = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"[i % 64] + s, i // 64
    return s
SAME, TRIO = code(7200000), code(3600000)
class Gram(H):
    def do_GET(self):
        p = self.path.split("?")[0]; u = lambda n: dict(image_versions2=dict(candidates=[dict(width=600, height=733, url=f"{HOST}:8101/f/{n}.jpg")]))
        if p.startswith("/f/"): return self.out(Path(p[3:]).read_bytes(), "image/jpeg")
        if p == "/accounts/login/": return self.out('<button onclick="1">Log in</button>', Set_Cookie="ds_user_id=5; Path=/; Max-Age=99999")
        if p == "/lichtfoto/reels/": return self.out('<title>Licht &amp; Foto (@lichtfoto)</title><body><header><img alt="lichtfoto\'s profile picture" width=150 height=150 src="/f/g9.jpg"></header>No reels')
        if p == "/lichtfoto/": return self.out('<title>Licht &amp; Foto (@lichtfoto)</title><body><header><img width=150 height=150 src="/f/g9.jpg"></header>' + "".join(f'<a href="/lichtfoto/p/{c}/" style="display:block;height:300px"><img src="/f/g9.jpg" width=90></a>' for c in (TRIO, SAME)))
        for c, v in ((SAME, u("g1")), (TRIO, dict(carousel_media=[u("g7"), u("g8"), u("g9")]))):
            if c in p and not p.startswith("/api/"): return self.out(f'<body><script type="application/json">{json.dumps(dict(a=dict(code=c, user=dict(username="lichtfoto"), caption=dict(text="Three rooms in the evening sun" if c == TRIO else "")) | v))}</script>')
        self.out("{}", "application/json", 404)
threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 8101), Gram).serve_forever, daemon=True).start()
for n, src in (7, "testsrc=s=900x1100"), (8, "yuvtestsrc=s=900x1100"), (9, "gradients=s=900x1100:c0=red:c1=blue:x0=0:y0=0:x1=900:y1=1100"): subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", src, "-frames:v", "1", f"g{n}.jpg"], check=True)
for n in (1, 4, 5): subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", ["smptebars=s=900x1100", "testsrc2=s=900x1100", "", "", "", "mandelbrot=s=900x1100"][0 if n == 4 else n], "-frames:v", "1", f"p{n}.jpg"], check=True)
threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 8103), Groq).serve_forever, daemon=True).start()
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
                h = c.recv(4096).split()[1].decode().rsplit(":", 1); o = socket.create_connection(("127.0.0.1" if h[0] == "10.0.2.2" else h[0], int(h[1])), 15); c.sendall(b"HTTP/1.1 200 OK\r\n\r\n"); threading.Thread(target=tube, args=(c, o), daemon=True).start(); tube(o, c)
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
        shot("failed"); print(re.sub(r".*(SessionStore|Network request|settings.services|MozAfterPaint).*\n", "", sh("logcat", "-d", "-s", "Office:*", "MultiFacePost:*", "MultiFaceSave:*", "AndroidRuntime:E")).replace("MozAfterPaint", "")[-9000:]); print(done[-9:], who)
        if ui: print(ui.js("JSON.stringify([S.offices,S.runs,S.work,S.line.slice(0,5),S.done.slice(0,6),S.person,S.paused,S.auto,S.online])", False)[:5000]); print(ui.js("JSON.stringify([S.talk,S.lost,S.links,S.people,S.testers,C.all.map(c=>[c.office,c.to,c.who,c.state,c.why]),S.entries])", False)[:5000])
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
data = dict(made=220, offices=[office("o1", "Nordlicht Haus"), office("o2", "Casa Verde"), office("o3", "Fjord Living", page="Somebody Else")], entries=[video(1, "o1"), video(2, "o2"), video(3, "o3"), video(4, "o1"), video(5, "o2"), video(6, "o3")], sendNo=1, sends=[dict(no=1, entry="v9", post="phone:v9", office="o1", to="yt", title="An older one", state="failed", text="Not published, Studio says: Checks complete. Claimed content found.", auto=True, at=now - 3600000, end=now - 3500000) | {"in": True}], settings=dict(asleep="1", gap="1", work="2", keep="7"))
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
bad.add("w1"); hidden.add(("w1", "tt")); drafts.add(("w2", "yt")); ui.js("tab('home');show('work')"); time.sleep(1); shot("5-work"); ui.js("tab('home');setIt('autopilot','1')")
until("two offices work at the same time", "S.runs.length===2", 60); ui.js("tab('home')"); time.sleep(5); shot("6-running"); ui.js("tab('line')"); time.sleep(1); shot("7-line")
# A look over the shoulder of an office at work: the same page, watched only, and it goes on.
ui.js("tab('home')"); time.sleep(1); ui.js("show('wall')"); until("the wall shows both at work in small pictures", "document.querySelectorAll('#wall .walls button').length>=2&&document.querySelectorAll('#wall .shot_ img').length>=1", 45); time.sleep(2); shot("35-wall"); ui.js("back()"); time.sleep(1); ui.js("document.querySelector('.list .who_').click()"); until("the very page opens", lambda: re.search(r"ResumedActivity.*\.Live", top()), 30); time.sleep(6); shot("25-live"); time.sleep(9); shot("26-live-on"); sh("shell", "input", "tap", "500", "1200"); time.sleep(2)
sh("shell", "input", "keyevent", "4"); time.sleep(2); check("back in the app, the posts went on", ui.js("S.runs.length>=1")); shot("27-home")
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
# Each post is looked for in the account's own list; one that its site does not show is told.
ui.js(f"app.tie('sheet','{HOST}:8105/exec')"); until("the Sheet is connected", "S.sheet.on&&S.sheet.at>0&&!S.sheet.error", 60)
until("a claimed one goes out all the same, is confirmed and marked", "S.done.some(s=>s.office==='o1'&&s.to==='yt'&&s.no>1&&S.links[s.no]?.[1]==='confirmed'&&S.links[s.no][3].includes('Claimed'))", 240)
check("what a claim held back before is looked for, not posted twice", ui.js("S.links[1]?.[1]==='confirmed'"), ui.js("JSON.stringify(S.links)"))
until("every public post is confirmed by its account's own list", "S.done.filter(s=>s.state==='shared'&&!(s.office==='o2'&&s.to==='tt')&&!(s.office==='o3'&&s.to==='yt')).every(s=>stand(s.no)==='confirmed')", 240)
until("a draft and one that is not there are told", "S.lost.length===2&&S.lost.some(x=>x.office==='o2'&&x.to==='tt'&&x.stand==='missing')&&S.lost.some(x=>x.office==='o3'&&x.to==='yt'&&x.stand==='draft')", 240)
check("only the confirmed ones are counted", ui.js("S.stats[0].reduce((a,b)=>a+b)===Object.values(S.links).filter(l=>l[1]==='confirmed').length"), ui.js("JSON.stringify([S.stats,S.links])"))
check("a notice says it on the phone", "Confirmed: Nordlicht Haus" in sh("shell", "dumpsys", "notification", "--noredact")); ui.js("show('needs')"); time.sleep(1); shot("16-lost")
drafts.clear(); ui.js("app.again(S.lost.find(x=>x.stand==='draft').no)"); until("published by hand: it is confirmed after another look", "S.lost.length===1", 90)
until("the Sheet has all of it", lambda: (s := states()).get(("Casa Verde", "tt", "Clip 2")) == "missing" and s.get(("Fjord Living", "yt", "Clip 3")) == "confirmed" and any(r["note"].startswith("Claimed") and r["state"] == "confirmed" for r in rows.values()) and any(r["state"] == "waiting" and "limit" in r["note"] for r in rows.values()) and not any(r["state"] == "failed" for r in rows.values()), 60); print("     ", list(rows.values())[:3])
ui.js("app.found(S.lost[0].no,true);back()"); until("and a word settles it, whatever a look says that was on its way", "S.lost.length===0", 20); time.sleep(12); check("it stays settled", ui.js("Object.values(S.links).filter(l=>l[6]==='phone:v2'&&l[1]==='confirmed').length>=2"), ui.js("JSON.stringify(S.links)")); ui.js("show('gsheet')"); time.sleep(1); shot("28-sheet"); ui.js("back()")
# Telegram is closed here: the messages go through the script of the Sheet.
ui.js("show('gram');app.tie('bot','123456789:'+'A'.repeat(35))"); until("the bot is known, its chat not yet", "S.gram.bot==='mf_test_bot'&&!S.gram.chat", 90); time.sleep(1); shot("29-gram"); start_.append(1); ui.js("app.tieTest('bot')"); until("after Start it is connected", "S.gram.chat&&S.gram.name==='Naimat'&&S.gram.way==='sheet'&&!S.gram.error", 60); time.sleep(1); shot("30-gram"); ui.js("back()")
ui.js("app.tie('door','tg://proxy?server=x');app.tie('bot','abc')"); time.sleep(1); check("a wrong token and a wrong proxy change nothing", ui.js("S.gram.on&&S.gram.chat&&!S.gram.door"))
check("no secret comes to the page or stands open in a file", "AAAAAAAAAA" not in ui.js("JSON.stringify(S)") + me("sh", "-c", "'cat shared_prefs/*.xml files/data.json'"))
# A person takes over, does nothing, and gives it back: the list decides, not the app.
ui.js("app.post('v6','o3','yt',false)"); until("a member's own post runs", "S.runs.some(r=>r.office==='o3')", 60); ui.js("app.watch('o3')"); until("its page has the video", "S.runs.some(r=>r.office==='o3'&&/title|description|last page|%|check/i.test(r.text)&&!/internet/i.test(r.text))", 90); n = len(done); button("Take over"); time.sleep(2); button("Take over"); until("the person has it", "S.runs.some(r=>/you have it/i.test(r.text))", 20); time.sleep(4); shot("31-taken"); button("I am done"); until("the app looks instead of believing", "S.done.some(s=>s.entry==='v6'&&stand(s.no)==='checking')", 30); shot("32-over"); sh("shell", "input", "keyevent", "4")
until("it is not there, and is told", "S.lost.some(x=>x.office==='o3'&&x.stand==='missing')", 200); check("nothing was posted meanwhile", len(done) == n); until("Telegram says it too", lambda: any("Fjord Living" in t and "is not in the list" in t for t in chat), 60)
# One creator rests, the others go on; and nothing of it is lost.
ui.js("brand('o2');pauseOf('o2',true)"); until("a paused creator plans nothing", "S.offices[1].paused&&!S.line.some(r=>r.office==='o2')&&S.line.some(r=>r.office==='o1')", 30); time.sleep(1); shot("36-paused"); ui.js("pauseOf('o2',false)"); until("resumed, its videos are where they were", "!S.offices[1].paused&&S.line.some(r=>r.office==='o2'&&r.id==='v5')", 30)
# Home: one row for each creator, when the last post went out and when the next one goes.
ui.js("back();tab('home')"); time.sleep(1); rows_ = ui.js("JSON.stringify([...document.querySelectorAll('.t_ .r_')].map(r=>[...r.children].slice(1).map(x=>x.textContent)))"); print("     ", rows_)
check("every creator has one row with its last and next post", ui.js("document.querySelectorAll('.t_ .r_').length===S.offices.length&&S.offices.every(o=>o.last>0)&&[...document.querySelectorAll('.t_ .r_')].every(r=>/just now|ago/.test(r.textContent))")); shot("38-home")
# The own number: none means none by itself, and five are five. A new account waits for the next day, a used one does not.
ui.js("app.patch('o1',JSON.stringify({inDay:0}))"); until("0 a day: nothing is planned for it", "S.offices[0].day.per===0&&!S.line.some(r=>r.office==='o1')", 20); ui.js("app.patch('o1',JSON.stringify({inDay:5}))"); until("5 a day are 5", "S.offices[0].day.per===5&&S.line.some(r=>r.office==='o1')", 20)
ui.js("app.patch('o1',JSON.stringify({inDay:2,age:'new',kind:'client'}))"); until("called new: nothing today, then it goes on", "S.offices[0].day.per===0&&S.offices[0].day.warm===1&&S.line.some(r=>r.office==='o1')&&S.line.filter(r=>r.office==='o1').every(r=>new Date(r.at).toDateString()!==new Date().toDateString())", 20); time.sleep(1); check("Home tells office and clients apart", ui.js("[...document.querySelectorAll('#v-home .seg button')].map(b=>b.textContent).join()===`All ${S.offices.length},Office ${S.offices.length-1},Clients 1`"), ui.js("[...document.querySelectorAll('#v-home .seg button')].map(b=>b.textContent).join()"))
ui.js("brand('o1')"); time.sleep(1); shot("39-new"); ui.js("show('warm')"); time.sleep(1); shot("40-slow"); ui.js("back();back();app.patch('o1',JSON.stringify({age:'long',kind:'office'}))"); until("called used: its own number at once", "S.offices[0].day.per===2", 20); ui.js("brand('o2')"); time.sleep(0.5)
# Check duplicate: nothing is searched while it is off; on, what YouTube has already is left out with the reason.
check("nobody searched on YouTube until now", not looked); tubes.extend([("Clip 5 one", "0:09", "Somebody"), ("Clip 5 one #shorts", "0:03", "Casa Verde")])
ui.js("twin_('o2')"); until("the same title and length is left out, with the reason", "S.twins.length===1&&S.twins[0].id==='v5'&&/0:03, on Casa Verde/.test(S.twins[0].why)&&!S.line.some(r=>r.office==='o2'&&r.id==='v5')", 120); print("     ", looked, ui.js("S.twins[0].why")); check("only this creator was looked up", all("Clip 5" in x for x in looked), str(looked))
ui.js("back();shelf='next';tab('line');document.querySelector('#next h2:last-of-type')?.scrollIntoView()"); time.sleep(1); shot("37-left-out"); ui.js("app.twinAnyway('phone:v5','o2')"); until("Post it anyway brings it back", "!S.twins.length&&S.line.some(r=>r.office==='o2'&&r.id==='v5')", 30); ui.js("app.patch('o2',JSON.stringify({twin:false}))"); until("Telegram said why", lambda: any("left out" in t and "Casa Verde" in t for t in chat), 60)
# The comments of all offices in one list, and an answer from the office's own account.
ui.js("C.office='o1';show('comments');app.talkNow('o1')"); until("the comments of three sites stand in one list", "C.all.filter(c=>c.office==='o1').length===9&&S.talk.reading===0", 200); time.sleep(1); shot("17-comments")
check("spam is marked, nothing is answered by itself", ui.js("C.all.filter(c=>c.spam).length>=3") and not answers)
ui.js("app.addKey('t','gsk_test_1234567')"); until("a key is there", "S.keys.length===1", 20)
for n, to in enumerate(("fb", "yt", "tt")):
    ui.js(f"answer(C.all.find(c=>c.office==='o1'&&c.to==='{to}'&&c.who==='tom.build').id)")
    if to == "yt": time.sleep(1); shot("33-suggested"); check("YouTube's own suggestion stands first, the AI waits for a tap", ui.js("$('answer').textContent.includes('Thank you!!')&&!C.ideas")); ui.js("[...document.querySelectorAll('#answer button')].find(b=>b.textContent==='Write three more').click()")
    until("three answers to choose from", "C.ideas?.replies?.length===3&&$('answer').textContent.includes('90 cm')", 30)
    if not n: ui.js("document.querySelectorAll('.idea')[0].click()"); time.sleep(.5); shot("18-answer")
    ui.js(f"$('a-text').value='It is 90 cm wide, dear Tom {n}';send_()"); until(f"it goes out on {to}", lambda: any(a["to"] == to and a["who"] == "tom.build" and a["text"] == f"It is 90 cm wide, dear Tom {n}" and a["me"] == "w0" for a in answers), 120); until("and is noted", f"C.all.some(c=>c.office==='o1'&&c.to==='{to}'&&c.state==='done')", 40)
check("each answer went out once", len(answers) == 3, str(answers))
until("good comments got a heart by themselves, spam did not", lambda: {h["who"] for h in hearts} == {"Mia K.", "tom.build"}, 200); check("each once", len(hearts) == len({(h["who"], h["me"]) for h in hearts}), str(hearts)); until("the list shows it", "C.all.some(c=>c.office==='o1'&&c.to==='yt'&&c.who==='Mia K.'&&c.heart)", 60)
# Several at once: chosen in the list, sent one after the other in one visit.
ui.js("show('comments')"); time.sleep(1); ui.js("var y=(w,to)=>C.all.find(c=>c.office==='o1'&&c.to===to&&c.who===w).id;takeTip(y('Mia K.','yt'),1);C.chosen[y('Earn Now','yt')]='No thanks';C.chosen[y('Mia K.','fb')]='Danke, Mia!';SHEETS.comments()"); time.sleep(1); shot("34-chosen"); ui.js("sendAll()")
until("all three go out, YouTube's own words whole", lambda: sorted((a["to"], a["who"], a["text"]) for a in answers[3:]) == [("fb", "Mia K.", "Danke, Mia!"), ("yt", "Earn Now", "No thanks"), ("yt", "Mia K.", COMMENTS[0]["tips"][1])], 200); until("and are noted", "C.all.filter(c=>c.office==='o1'&&c.state==='done').length===6", 40); ui.js("tab('home')")
# A shared folder: a picture with words from the AI, and a folder of two as one album with the client's words.
ui.js("draft=copyOf('o1');draft.sources=['drive:ROOTROOTROOT'];app.saveOffice(JSON.stringify(draft))")
until("the folder's pictures come in", "S.entries.filter(e=>/drive/.test(e.from)&&!e.video&&e.title).length===2", 240)
pic = json.loads(ui.js("JSON.stringify(S.entries.filter(e=>/drive/.test(e.from)).map(e=>[e.id,e.n,e.title]))")); album, one = [x for x in pic if x[1] == 2][0], [x for x in pic if x[1] == 1][0]
check("the album has the client's words, the picture some of its own", album[2] == "Words of the client" and one[2] == "How does this light look on me", str(pic)); check("they stand in the line, for Facebook only", ui.js(f"S.line.some(r=>r.id==='{one[0]}')&&S.line.filter(r=>r.id==='{one[0]}'||r.id==='{album[0]}').every(r=>r.to==='fb')"), ui.js("JSON.stringify(S.line.slice(0,9))")[:900])
until("no office is busy", "S.runs.length===0&&S.talk.reading===0", 200); n = len(done); ui.js(f"app.post('{album[0]}','o1','fb',false)"); until("two pictures go out as one post", lambda: any(d.get("names") and len(d["names"]) == 2 and d["text"].startswith("Words of the client") and "#sommer" in d["text"] for d in done[n:]), 200)
until("noted as posted", "S.runs.length===0", 60); ui.js(f"app.post('{one[0]}','o1','fb',false)"); until("and the single one with its words", lambda: any(d.get("names") and len(d["names"]) == 1 and d["text"].startswith("How does this light") for d in done[n:]), 200); print("     ", [d.get("names") for d in done[n:]])
ui.js("brand('o1')"); time.sleep(1.5); shot("19-office"); until("noted", "S.runs.length===0", 60)
# Instagram: the photo and name of the office at once, a whole album as one post, and a picture that the folder had already is known again.
subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", "p1.jpg", "-vf", "scale=600:-1", "-q:v", "9", "g1.jpg"], check=True); ui.js("setIt('autopilot','0');app.signIn('instagram')"); until("the testing account is signed in", "S.testers.some(t=>t.site==='instagram'&&t.signed)", 40); time.sleep(3)
ui.js("draft=copyOf('o1');draft.sources.push('instagram:lichtfoto');draft.take={'instagram:lichtfoto':'photo'};app.own('instagram:lichtfoto');app.saveOffice(JSON.stringify(draft))"); until("the photo of the office comes with the autopilot off", "!!S.people['instagram:lichtfoto']?.face&&S.people['instagram:lichtfoto'].name.startsWith('Licht')", 120)
ui.js("back();tab('offices')"); time.sleep(1.5); shot("22-face"); ui.js("app.patch('o1',JSON.stringify({take:{'instagram:lichtfoto':'photo'}}));app.old('o1','[]',0);setIt('autopilot','1')")
until("the album is fetched whole", "S.entries.some(e=>e.from==='instagram:lichtfoto'&&e.n===3)", 200); time.sleep(15); until("the picture that the folder had already is not taken twice", lambda: "instagram:" + SAME + "|o1|fb\tsame" in me("cat", "files/register.log") or "instagram:" + SAME in me("cat", "files/register.log") and not ui.js("S.entries.some(e=>e.from==='instagram:lichtfoto'&&e.n===1)"), 120)
until("no office is busy again", "S.runs.length===0", 120); n = len(done); ui.js("app.post(S.entries.find(e=>e.from==='instagram:lichtfoto'&&e.n===3).id,'o1','fb',false)"); until("and goes out as one post with three pictures", lambda: any(len(d.get("names") or []) == 3 for d in done[n:]), 200); until("noted", "S.runs.length===0", 60)
# The report of the week for a client.
ui.js("app.paper('o1',7)"); time.sleep(7); shot("23-share"); (SHOTS / "i-24-report.png").write_bytes(subprocess.run(["adb", "exec-out", "run-as", APP, "cat", "files/videos/report-o1.png"], capture_output=True).stdout); check("the client's report is a picture", (SHOTS / "i-24-report.png").stat().st_size > 20000); sh("shell", "input", "keyevent", "4"); time.sleep(2)
# Name and address of an account, and a site that the office does not need.
ui.js("app.patch('o1',JSON.stringify({mail:{fb:'haus@example.org'},names:{fb:'Haus'}}));allFind='haus@';allTo='';show('all')"); until("found by its address", "$('all-list').querySelectorAll('.line').length===1", 20); time.sleep(.5); shot("20-all"); check("the browser knows it", "haus@example.org" in me("cat", "files/rooms.json")); ui.js("allFind='';tab('home')")
ui.js("app.site('o1','tt',false)"); until("TikTok is taken out", "S.offices[0].gone?.tt&&!S.offices[0].tt&&!S.line.some(r=>r.office==='o1'&&r.to==='tt')", 20); ui.js("app.browse('o1','tt','')"); time.sleep(9); shot("21-two-tabs"); sh("shell", "input", "keyevent", "4"); time.sleep(3); ui.js("app.site('o1','tt',true)"); until("and comes back, still signed in", "S.offices[0].tt==='in'&&!S.offices[0].gone?.tt", 40)
until("the confirmed ones reached Telegram", lambda: any("✅" in t for t in chat), 60); print("     ", chat[-1][:300])
check("no video went twice", len({(d["who"], d["to"], d["text"]) for d in done}) == len(done))
check("the next one keeps its distance", len([1 for d in done if d["who"] == "w0"]) == 6 and ui.js("S.line.some(r=>r.office==='o1'&&r.at>Date.now()+18e5)"), ui.js("JSON.stringify(S.line.map(r=>[r.office,r.to,Math.round((r.at-Date.now())/6e4)]))"))
# Killed in the middle: what was not pressed goes again, once.
n = len(done); ui.js("app.post('v5','o2','fb',false);app.post('v4','o1','fb',false)"); until("a member's Post now does not wait", "S.runs.length===2", 60); time.sleep(6)
sh("root"); time.sleep(4); sh("wait-for-device"); [sh("shell", "kill", "-9", p) for p in sh("shell", f"pidof {APP} {APP}:web").split()]; time.sleep(6); start()
until("after a kill nothing is running that is not there", "S.runs.length===0||S.runs.every(r=>r.text)", 30); time.sleep(3)
said = ui.js("JSON.stringify(S.offices.map(o=>[o.name,o.fbNow]))"); print("     ", said, len(done) - n)
ui.js("app.post('v5','o2','fb',true)"); until("and it goes again on a press", lambda: any(d["who"] == "w1" and d["text"].startswith("Clip 5") for d in done[n:]), 200)
# A new office through the page itself, with a proxy of its own.
ui.js("adding();N.name='Austria Client';SHEETS.add();$('n-line').value='10.0.2.2:9:a:b';testLine()"); until("a dead proxy is told", "N.got&&!N.got.ok&&$('add').textContent.includes('It does not work')", 60)
ui.js("$('n-line').value='10.0.2.2:8881:client:secretword';testLine()"); until("a good one says its country and address", "N.got?.ok&&!!N.got.ip&&N.got.country.length===2", 60); time.sleep(1); shot("14-add")
check("its password never comes back to the page", "secretword" not in ui.js("JSON.stringify([S,N.got])")); ui.js("made()"); until("the office is made", "S.offices.length===4&&open==='brand'", 20); until("and its browser opens at once, a person is in it", "S.person===S.offices[3].id", 60); time.sleep(3); shot("15-made"); sh("shell", "input", "keyevent", "4"); until("back in the app", "!S.person", 20)
check("nothing posts before it is started, and its proxy is not on the screen", ui.js("!S.offices[3].auto&&!('proxy' in S.offices[3].room)&&S.offices[3].room.net==='proxy'")); check("sealed in the file too", "secretword" not in me("cat", "files/data.json", "files/rooms.json"))
ui.js("adding();N.name='Twin';SHEETS.add();$('n-line').value='10.0.2.2:8881:client:secretword';testLine()"); until("a second office with the same proxy is warned", "N.got?.used==='Austria Client'", 60); ui.js("back();tab('home')")
# The locked backup, and a phone that knows nothing.
ui.js("app.lock('correct horse',false)"); until("a locked backup is saved", "JSON.parse(app.vault()).at>0", 90); until("and on Telegram, with its own number", lambda: any(re.match(r"MultiFace-\d{4}-\d{4}-\d\d-\d\d-\d{4}\.mfb", f[0].get("name", "")) for f in files), 90); print("     ", files[-1][1][:200]); ui.js("show('vault')"); time.sleep(1); shot("10-backup")
f = sh("shell", "ls /sdcard/Download/MultiFace/*.mfb").split()[-1]; sh("pull", f, "backup.mfb"); raw = Path("backup.mfb").read_bytes(); check(f"{len(raw)} bytes, and nothing can be read in it", raw.startswith(b"MULTIFACE3") and b"c_user" not in raw and b"Casa" not in raw)
sh("uninstall", APP); sh("install", "-r", "-g", APK); sh("push", "backup.mfb", "/data/local/tmp/backup.mfb"); sh("shell", f"chmod 644 /data/local/tmp/backup.mfb; run-as {APP} mkdir files; run-as {APP} cp /data/local/tmp/backup.mfb files/backup.mfb")
start("--es", "backup", "backup.mfb"); check("the new phone knows nothing", ui.js("S.offices.length===0")); ui.js("app.unlock('wrong word')"); until("a wrong password opens nothing", "$('ask').open&&$('ask').textContent.includes('does not open')", 30)
ui.js("app.unlock('correct horse')"); until("the offices are back", "S.offices.length===4", 40); check("with the keys, the Sheet, Telegram and the record", ui.js("S.keys.length===1&&S.sheet.on&&S.gram.on&&S.gram.chat&&S.done.length>5"), ui.js("JSON.stringify([S.keys.length,S.sheet,S.gram,S.done.length])")); until("and signed in, without a password", "S.offices.slice(0,3).every(o=>o.signed?.fb&&o.signed?.tt)", 90); time.sleep(1); shot("11-welcome"); r = [x for x in json.loads(me("cat", "files/rooms.json")) if x["net"] == "proxy"]; check("the proxy came along, sealed anew", len(r) == 1 and len(r[0]["proxy"]) > 40 and r[0]["country"] != "" and "secretword" not in me("cat", "files/data.json", "files/rooms.json"), str([(x["name"], len(x["proxy"]), x["country"]) for x in r]))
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
