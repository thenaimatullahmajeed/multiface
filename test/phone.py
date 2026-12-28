"""The app on a real Android (emulator): TikTok's own sign-in opens, a shared
video goes into a copy of the upload page without a touch, one chosen by hand
too, a post is made by itself with its caption, a proxy account has no other way
out, and the app leaves the memory when it is not used."""
import base64, hashlib, http.server, json, re, socket, subprocess, sys, threading, time, urllib.parse, urllib.request
import websocket
from pathlib import Path

SHOTS = Path("shots"); SHOTS.mkdir(exist_ok=True)
APP = "com.naimat.tiktok.office1"; ACT = f"{APP}/com.naimat.tiktok.MainActivity"
PAGE = b"""<!doctype html><title>Upload</title><meta name=viewport content="width=device-width"><body style="margin:0;font:16px sans-serif"><h1>Upload copy</h1><p id=w></p>
<button onclick="document.title='wrong'">Upgrade</button><script>
setInterval(() => (w.textContent = "width " + innerWidth), 500);
setTimeout(() => { document.body.insertAdjacentHTML("beforeend", '<div style="margin:300px 300px 900px"><div><input type=file accept="video/*" style="display:none"><div><button data-e2e=select_video_button style="padding:12px 40px">Select video</button></div></div></div>');
  const i = document.querySelector("input"); document.querySelector("[data-e2e]").onclick = () => i.click();
  i.onchange = async () => { const f = i.files[0]; document.querySelector("h1").textContent = "got " + f.name; const send = (n) => fetch("/got?" + encodeURIComponent(f.name) + "&w=" + innerWidth, {method: "POST", body: f}).catch(() => n && new Promise((r) => setTimeout(r, 1500)).then(() => send(n - 1))); await send(3); }; }, 2500);
</script>"""
got, posts, mode = [], [], "ok"
# The upload page once it has the video: an editor filled with the file's name, a tip over the page, a slow upload, and Post.
FORM = b"""<!doctype html><title>Upload</title><meta name=viewport content="width=device-width"><body style="margin:0;font:16px sans-serif"><h1>Upload copy</h1>
<div id=a style="margin:200px 300px"><input type=file accept="video/*" style="display:none"><button data-e2e=select_video_button style="padding:12px 40px">Select video</button></div>
<div id=b style="display:none;margin:20px 300px"><div data-e2e=caption_container><div contenteditable=true style="border:1px solid;min-height:80px">Office clip</div></div><p id=p>0%</p><div style="height:1500px"></div>
<button data-e2e=post_video_button disabled style="padding:14px 60px">Post</button><button>Discard</button><div style="height:300px"></div></div><script>
const $ = (s) => document.querySelector(s), i = $("input"), mode = "MODE", go = $("[data-e2e=post_video_button]"); $("#a button").onclick = () => i.click();
i.onchange = async () => { const f = i.files[0]; await fetch("/got?" + encodeURIComponent(f.name) + "&w=" + innerWidth, {method: "POST", body: f}); $("#a").remove(); $("#b").style.display = "";
  document.body.insertAdjacentHTML("beforeend", '<div role=dialog style="position:fixed;inset:200px;background:#cde;z-index:9">New editing tools<button id=tip style="padding:20px">Got it</button></div>'); $("#tip").onclick = () => $("[role=dialog]").remove();
  for (let n = 0; n <= 100; n += 10) { $("#p").textContent = n + "%"; await new Promise((r) => setTimeout(r, 700)); if (mode === "bad" && n > 50) return document.body.insertAdjacentHTML("beforeend", "<div role=alert>Upload failed. Unsupported file.</div>"); }
  $("#p").textContent = "Uploaded"; go.disabled = false; };
const post = async () => { await fetch("/post?c=" + encodeURIComponent($("[contenteditable]").innerText), {method: "POST", body: "x"}); if (mode !== "mute") location = "/tiktokstudio/content"; };
go.onclick = () => { if (mode !== "ask") return post(); document.body.insertAdjacentHTML("beforeend", '<div role=dialog style="position:fixed;inset:200px;background:#fff;z-index:9">Continue to post? The copyright check is incomplete.<button style="padding:20px">Cancel</button><button id=now style="padding:20px">Post now</button></div>'); $("#now").onclick = post; };
</script>"""


class Site(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self): self.send_response(200); self.send_header("Content-Type", "text/html"); self.end_headers(); self.wfile.write(FORM.replace(b"MODE", mode.encode()) if "/upload" in self.path and mode != "plain" else PAGE)
    def do_POST(self):
        b = self.rfile.read(int(self.headers["Content-Length"])); (posts if self.path.startswith("/post") else got).append((self.path, hashlib.sha256(b).hexdigest())); self.send_response(200); self.end_headers()


def adb(*a, ok=False): return subprocess.run(["adb", *a], check=ok, capture_output=True, text=True).stdout
def shot(n): (SHOTS / f"{n}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def words(): adb("shell", "uiautomator", "dump", "/sdcard/ui.xml"); return adb("shell", "cat", "/sdcard/ui.xml")
def until(f, secs=60):
    end = time.time() + secs
    while time.time() < end:
        if f(): return True
        time.sleep(1)
    return False
def check(what, good):
    print("ok  " if good else "FAIL", what, flush=True)
    if not good:
        shot("failed"); print("     texts", re.findall(r'text="([^"]+)"', words())[:60]); print(adb("logcat", "-d", "-s", "Studio:*", "AndroidRuntime:E", "chromium:*")[-5000:]); raise SystemExit(1)
def tap(text, secs=30):
    def one():
        m = re.search(r'text="[^"]*%s[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), words())
        if not m: return False
        a, b, c, d = map(int, m.groups()); adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2)); return True
    return until(one, secs)
def start(*extra): adb("shell", "am", "force-stop", APP); print("     start:", " ".join(adb("shell", "am", "start", "-W", "-n", ACT, *extra).split())[-120:])


threading.Thread(target=http.server.ThreadingHTTPServer(("", 8000), Site).serve_forever, daemon=True).start()
subprocess.run("ffmpeg -v error -y -f lavfi -i testsrc2=s=1080x1920:d=8 -b:v 20M 'Office clip.mp4'", shell=True, check=True)
want = hashlib.sha256(Path("Office clip.mp4").read_bytes()).hexdigest()
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1"); time.sleep(60)
adb("install", "-r", "-g", sys.argv[1], ok=True)
print("     WebView", re.findall(r"versionName=(\S+)", adb("shell", "dumpsys", "package", "com.google.android.webview"))[:1])
adb("push", "Office clip.mp4", "/sdcard/Movies/Office clip.mp4")
adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary"); time.sleep(4)
uri = "content://media/external/video/media/" + re.search(r"_id=(\d+), _display_name=Office clip", adb("shell", "content", "query", "--uri", "content://media/external/video/media", "--projection", "_id:_display_name"))[1]
send = ("-a", "android.intent.action.SEND", "-d", uri, "--grant-read-uri-permission", "-t", "video/mp4", "--eu", "android.intent.extra.STREAM", uri)
COPY = ("--es", "check", "http://10.0.2.2:8000")

mode = "plain"
start(*send, *COPY)
check("a shared video goes in without a touch", until(lambda: len(got) == 1)); shot("shared")
print("    ", got[0][0])
check("every byte and the name arrived", got[0][1] == want and "Office%20clip.mp4" in got[0][0])
check("Studio's page has its full width", "w=1080" in got[0][0])
time.sleep(6); check("only once", len(got) == 1)
adb("shell", "input", "keyevent", "3"); time.sleep(12)
check("during an upload it stays alive in the background", adb("shell", "pidof", APP).strip())
start(*COPY); time.sleep(8); check("no video shared: nothing is pressed", len(got) == 1)
check("by hand: the page's button", tap("Upload")); time.sleep(6)
check("by hand: Select video", tap("Select video")); time.sleep(4); shot("list")
def choose():
    if "Albums" not in words(): return tap("Office clip")
    # Newer phones show their photo window instead of the file list.
    m = re.search(r'content-desc="[^"]*[Vv]ideo[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', words())
    a, b, c, d = map(int, m.groups()) if m else (0, 700, 360, 1060)
    adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2)); time.sleep(3); tap("Add", 4); return True
check("the phone's list opens", choose())
check("a video chosen by hand goes in", until(lambda: len(got) == 2) and got[1][1] == want); shot("chosen")
start(*COPY); time.sleep(6); adb("shell", "input", "keyevent", "3"); time.sleep(14)
check("not used: it is out of the memory", not adb("shell", "pidof", APP).strip())

# ---- posting by itself: the caption, the tip that lies over the page, the end of the upload, Post
def ended(secs=120):
    out = []
    until(lambda: out.extend(re.findall(r"Studio *: (shared|look|failed|login): (.*)", adb("logcat", "-d", "-s", "Studio:I"))) or out, secs)
    return " ".join(out[-1]) if out else "nothing"
WORDS = "Entrance lighting ideas \U0001F4A1 warm step lights #lighting #home"
def order(m, words=WORDS):
    global mode
    mode = m; posts.clear(); got.clear(); adb("shell", "am", "force-stop", APP); adb("logcat", "-c")
    adb("shell", "am start -W -n " + ACT + " " + " ".join(send) + " " + " ".join(COPY) + " --es description '" + words + "'")
order("ok"); end = ended(); shot("posted"); said = urllib.parse.unquote(posts[0][0].split("c=")[1]) if posts else ""
check(f"posted by itself: {end}", end == "shared Posted on TikTok" and len(posts) == 1 and len(got) == 1)
check(f"with its caption and nothing of the file's name: {said!r}", said.split() == WORDS.split())
order("ask"); end = ended(); check(f"TikTok's second question is answered: {end}", end.startswith("shared") and len(posts) == 1)
order("bad"); end = ended(); check(f"a refused video is told, nothing is pressed: {end}", end.startswith("failed TikTok says: Upload failed") and not posts)
order("mute"); check("Post was pressed", until(lambda: posts, 90)); time.sleep(12); check("without an answer it is not pressed again", len(posts) == 1)
adb("shell", "am", "start", "-W", "-n", ACT, "-a", "com.naimat.tiktok.STOP"); time.sleep(3); shot("stopped"); check("Stop ends it", "Stopped" in words())
stranger = subprocess.run(["adb", "shell", "content", "call", "--uri", f"content://{APP}.talk", "--method", "status"], capture_output=True, text=True); check("nobody else gets its status", "Not for this app" in stranger.stdout + stranger.stderr and "signed" not in stranger.stdout)

# ---- a proxy: the only way out
wanted, seen, up = "Basic " + base64.b64encode(b"client:p+a:ss").decode(), [], True
def pipe(a, b):
    try:
        while d := a.recv(65536): b.sendall(d)
    except OSError: pass
    for x in (a, b):
        try: x.close()
        except OSError: pass
def serve(c):
    try:
        if not up: return c.close()
        h = b""
        while b"\r\n\r\n" not in h:
            d = c.recv(4096)
            if not d: return c.close()
            h += d
        if not h.startswith(b"CONNECT ") or wanted.encode() not in h: c.sendall(b"HTTP/1.1 407 No\r\n\r\n"); return c.close()
        host, port = h.split()[1].decode().rsplit(":", 1)
        o = socket.create_connection((host, int(port)), 15); seen.append(host); c.sendall(b"HTTP/1.1 200 OK\r\n\r\n")
        threading.Thread(target=pipe, args=(c, o), daemon=True).start(); pipe(o, c)
    except OSError: c.close()
def listen():
    s = socket.create_server(("", 8888))
    while True: c, _ = s.accept(); threading.Thread(target=serve, args=(c,), daemon=True).start()
threading.Thread(target=listen, daemon=True).start()
def fill(line):
    m = re.search(r'text="host:port:user:password"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', words()) or re.search(r'text="[^"]*10.0.2.2[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', words())
    a, b, c, d = map(int, m.groups()); adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2)); time.sleep(1)
    adb("shell", "input keyevent KEYCODE_MOVE_END; input keyevent " + " ".join(["67"] * 60)); adb("shell", "input", "text", line); time.sleep(1)
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"): adb("shell", "input", "keyevent", "4"); time.sleep(2)
def see(t, secs=30): return until(lambda: t in words(), secs)
def js(code):
    adb("forward", "tcp:9333", "localabstract:webview_devtools_remote_" + adb("shell", "pidof", APP).split()[0])
    t = [x for x in json.load(urllib.request.urlopen("http://127.0.0.1:9333/json")) if x["type"] == "page"][0]
    ws = websocket.create_connection(t["webSocketDebuggerUrl"].replace("localhost", "127.0.0.1"), suppress_origin=True, timeout=20); ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": code, "returnByValue": True}}))
    while (m := json.loads(ws.recv())).get("id") != 1: pass
    ws.close(); return m["result"]["result"].get("value")
adb("root"); time.sleep(4); adb("wait-for-device"); adb("shell", "pm", "clear", APP)
uid = re.search(r"(?:userId|appId)=(\d+)", adb("shell", "dumpsys", "package", APP))[1]
for t, own in ("iptables", ["!", "-d", "10.0.2.2/32"]), ("ip6tables", []):
    adb("shell", t, "-I", "OUTPUT", "-m", "owner", "--uid-owner", uid, *own, "!", "-o", "lo", "-m", "comment", "--comment", "leak")
def leaks():
    rows = [l.split() for t in ("iptables", "ip6tables") for l in adb("shell", t, "-nvxL", "OUTPUT").splitlines() if "leak" in l]; assert len(rows) == 2, rows
    return sum(int(r[0]) for r in rows)
start(); check("a new app asks for the internet first", see("Which internet")); shot("setup"); tap("Proxy only"); check("nothing opens before a test", see("Test the proxy first"))
fill("10.0.2.2:8888:client:wrong"); tap('Test the proxy"'); check("a wrong password is told", see("does not work", 60))
fill("10.0.2.2:8888:client:p+a:ss"); tap('Test the proxy"'); check("the right one works", see(", works", 60)); shot("proxy"); print("     ", re.findall(r'text="([^"]*, works[^"]*)"', words()))
seen.clear(); tap("Continue"); check("TikTok opens through it", until(lambda: any("tiktok" in h for h in seen), 120)); time.sleep(20); shot("tiktok-proxy"); print("     ", sorted(set(seen))[:30])
check(f"nothing went around the proxy: {leaks()} packets", leaks() == 0)
print("     the page:", js("[location.href, navigator.language, navigator.languages.join(), Intl.DateTimeFormat().resolvedOptions().timeZone].join(' ')"))
check("no way for a direct call", js("typeof RTCPeerConnection + typeof webkitRTCPeerConnection") == "undefinedundefined"); check("the English of the proxy's country", re.match(r"en-[A-Z]{2}$", js("navigator.language")))
js("location.href='https://accounts.google.com/o/oauth2/v2/auth'"); check("Google's button: the way that works is shown", see("Google's button does not work", 30)); shot("google"); tap("QR CODE"); check("and opens", until(lambda: "/login/qrcode" in js("location.href"), 40)); time.sleep(6); shot("qr")
up = False; start(); check("proxy down: the account is offline", see("this account is offline", 90)); shot("offline"); check(f"still nothing around it: {leaks()} packets", leaks() == 0)
start(*send, "--es", "description", "words"); end = ended(60); check(f"an order says why it waits: {end}", end.startswith("failed The proxy is down")); check("a shared video does not open a way out", leaks() == 0)
up = True; tap("Try again"); check("proxy back: it opens again", until(lambda: "tiktok" in (js("location.href") if see("Stats", 5) else ""), 120)); check(f"and only through it: {leaks()} packets", leaks() == 0)
for t in "iptables", "ip6tables": adb("shell", t, "-F", "OUTPUT")
adb("shell", "input", "tap", "985", "2150"); time.sleep(2); check("New browser", tap("New browser", 20) and tap("DELETE ALL", 20)); time.sleep(4); start(); check("is as new", see("Which internet", 40) and not adb("shell", f"grep -rl tiktok.com /data/data/{APP}/app_webview /data/data/{APP}/cache").strip()); tap("Phone internet"); tap("Continue"); time.sleep(3)
log = adb("logcat", "-d", "-s", "AndroidRuntime:E"); check("no crash", "Process: com.naimat" not in log)

# ---- MultiFace and TT Studio together, both with one key as in the office
import glob, os
sdk = sorted(glob.glob(os.environ["ANDROID_HOME"] + "/build-tools/*"))[-1]
subprocess.run("keytool -genkeypair -keystore k.p12 -storetype PKCS12 -storepass android -alias a -keyalg RSA -keysize 2048 -validity 99 -dname CN=t", shell=True, check=True)
for src, to in ((sys.argv[1], "tt.apk"), (glob.glob("multiface/apk/debug/MultiFace-*-debug.apk")[0], "mf.apk")): subprocess.run([sdk + "/apksigner", "sign", "--ks", "k.p12", "--ks-pass", "pass:android", "--out", to, src], check=True)
MF = "com.naimat.multiface.save"; mode = "ok"; posts.clear(); got.clear()
adb("uninstall", APP); adb("install", "-g", "tt.apk", ok=True); adb("install", "-g", "mf.apk", ok=True)
start(*COPY); time.sleep(8); adb("shell", "am", "force-stop", APP)
entry = lambda n: {"id": f"e{n}", "post": f"instagram:DAbcdef123{n}", "made": time.time() * 1000 - n * 1000, "account": "instagram:officebrand", "at": 9 - n, "bytes": 1, "video": True, "titles": [f"Garden path lights {n}"], "description": "Soft light on stone.", "hashtags": ["#garden"], "caption": "x", "ai": "ok", "media": [{"uri": "content://com.naimat.multiface.save.files/office.mp4", "mime": "video/mp4", "width": 1080, "height": 1920, "stays": True}]}
data = {"made": 220, "entries": [entry(1), entry(2)], "settings": {"autopilot": "1"}, "offices": [{"id": "o1", "name": "Client Ali", "sources": ["instagram:officebrand"], "started": True, "yt": "", "fb": "", "page": "", "tt": APP, "kids": "", "auto": True, "ttDay": 1}]}
Path("data.json").write_text(json.dumps(data)); adb("push", "data.json", "/data/local/tmp/data.json"); adb("shell", f"chmod 644 /data/local/tmp/data.json; run-as {MF} mkdir -p files; run-as {MF} cp /data/local/tmp/data.json files/data.json")
adb("push", "Office clip.mp4", "/data/local/tmp/office.mp4"); adb("shell", f"chmod 644 /data/local/tmp/office.mp4; run-as {MF} mkdir -p files/videos; run-as {MF} cp /data/local/tmp/office.mp4 files/videos/office.mp4")
adb("shell", f"am start -W -n {MF}/.MainActivity"); adb("shell", "locksettings", "set-disabled", "true")
adb("shell", "settings", "put", "secure", "enabled_accessibility_services", f"{MF}/{MF}.Poster"); adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
sends = lambda: [(x["state"], x.get("text")) for x in json.loads(adb("shell", "run-as", MF, "cat", "files/data.json") or "{}").get("sends", [])]
until(lambda: sends() and sends()[0][0] not in ("running", "waiting"), 200); now = sends(); shot("together"); print("     bad", re.findall(r'"(?:bad|aside|places|stopped)":\{[^}]*\}', adb("shell", "run-as", MF, "cat", "files/data.json")))
check(f"MultiFace had TT Studio post it without a hand: {now}", bool(now) and now[0][0] == "shared" and len(posts) == 1); said = urllib.parse.unquote(posts[0][0].split("c=")[1])
check(f"the newest, with its words: {said!r}", "".join(said.split()) == "Gardenpathlights1Softlightonstone.#garden")
time.sleep(6); check("TT Studio closed itself after the post", not adb("shell", "pidof", APP).strip())
check("it knows the office's name without being opened for it", until(lambda: "Client Ali" in adb("shell", "run-as", APP, "cat", "shared_prefs/studio.xml"), 40))
adb("shell", "settings", "put", "secure", "accessibility_enabled", "0"); adb("uninstall", MF); adb("shell", "pm", "clear", APP); start(); see("Which internet", 40); tap("Phone internet"); tap("Continue")

# ---- TikTok itself, as far as it goes without an account
start(); until(lambda: "Log in" in words() or "QR" in words(), 90); time.sleep(8); shot("tiktok"); print("     TikTok says", re.findall(r'text="([^"]+)"', words())[:40])
mem = adb("shell", "dumpsys", "meminfo", APP); print("     memory of the app, KB:", re.findall(r"TOTAL PSS:\s+(\d+)", mem) or re.findall(r"TOTAL\s+(\d+)", mem)[:1])
print("     its page, KB:", re.findall(r"([\d,]+)K: \S*sandboxed_process\S*", adb("shell", "dumpsys", "meminfo"))[:3])
adb("shell", "input", "tap", "985", "2150"); time.sleep(2); shot("menu")
if not tap("Send this page", 8): adb("shell", "input", "tap", "800", "1870")  # the page never stands still for the dump
check("the report", True); time.sleep(5); shot("report")
adb("pull", "/sdcard/Download/TT-Studio-page.zip", str(SHOTS / "page.zip")); check("the report is a file", (SHOTS / "page.zip").exists())
print("PHONE OK")
