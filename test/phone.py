"""The app on a real Android: Google's sign-in opens, a shared video goes into
the page without a touch, and so does one chosen by hand. The page here is a
small copy of Studio's upload window that sends back the file it was given."""
import base64, json, hashlib, http.server, re, socket, subprocess, threading, time
from pathlib import Path

SHOTS = Path("shots"); SHOTS.mkdir(exist_ok=True)
APP = "com.naimat.studio.office"
PAGE = b"""<!doctype html><title>Studio</title><body style="margin:0;font:16px sans-serif"><h1>Studio copy</h1><script>
setTimeout(() => {
  const p = document.createElement("ytcp-uploads-file-picker"), s = p.attachShadow({mode: "open"});
  p.style = "display:block;position:fixed;left:30px;top:60px;right:30px;height:900px;background:#eee";
  s.innerHTML = '<input type=file hidden><div style="position:absolute;top:420px;width:100%;text-align:center"><button id=select-files-button style="padding:12px 20px">Select files</button></div>';
  const i = s.querySelector("input");
  s.querySelector("button").onclick = () => i.click();
  i.onchange = async () => { const f = i.files[0]; document.querySelector("h1").textContent = "got " + f.name;
    await fetch("/got?" + encodeURIComponent(f.name), {method: "POST", body: f}); document.querySelector("h1").textContent = "uploaded " + f.name; };
  document.body.append(p);
}, 2500);
</script>"""
got = []
done = []
# The parts and names of Studio's upload window that the app relies on.
FORM = """<style>.hide{display:none}#textbox{min-height:30px;border:1px solid;white-space:pre-wrap}</style><h1>Studio copy</h1><script>
const mode = location.pathname.split("-")[1].split("/")[0];
setTimeout(() => { document.body.insertAdjacentHTML("beforeend", '<ytcp-uploads-file-picker style="display:block;position:fixed;left:30px;top:60px;right:30px;height:900px;background:#eee"><input type=file hidden><button id=select-files-button style="position:absolute;top:420px;left:40%;padding:12px 20px">Select files</button></ytcp-uploads-file-picker>');
  const p = document.querySelector("ytcp-uploads-file-picker"), i = p.querySelector("input"); p.querySelector("button").onclick = () => i.click();
  i.onchange = () => { p.remove(); form(i.files[0].name); }; }, 2000);
function form(name) {
  document.body.insertAdjacentHTML("beforeend", `<ytcp-uploads-dialog style="display:block"><div class="error-short"></div>
  <div id=one><div id=title-textarea><div id=textbox contenteditable>${name}</div></div><div id=description-textarea><div id=textbox contenteditable></div></div>
  <tp-yt-paper-radio-button name=VIDEO_MADE_FOR_KIDS_MFK role=radio>Yes</tp-yt-paper-radio-button><tp-yt-paper-radio-button name=VIDEO_MADE_FOR_KIDS_NOT_MFK role=radio>No</tp-yt-paper-radio-button></div>
  <div id=three class=hide><tp-yt-paper-radio-button name=PRIVATE role=radio>Private</tp-yt-paper-radio-button><tp-yt-paper-radio-button name=PUBLIC role=radio>Public</tp-yt-paper-radio-button></div>
  <ytcp-video-upload-progress style="display:block"><span class="progress-label">Uploading 5%</span></ytcp-video-upload-progress><ytcp-button id=next-button>Next</ytcp-button><ytcp-button id=done-button class=hide>Publish</ytcp-button></ytcp-uploads-dialog>`);
  const q = (s) => document.querySelector(s), kids = () => q("#one [aria-checked=true]"); let n = 0;
  document.querySelectorAll("tp-yt-paper-radio-button").forEach((x) => (x.onclick = () => { x.parentNode.querySelectorAll("tp-yt-paper-radio-button").forEach((y) => y.setAttribute("aria-checked", y === x)); }));
  q("#next-button").onclick = () => { if (!kids()) return; if (++n >= 3) { for (const s of ["#one", "#next-button"]) q(s).className = "hide"; for (const s of ["#three", "#done-button"]) q(s).className = ""; } };
  const say = ["Uploading 40% ... 1 minute left", "Upload complete ... Processing will begin shortly", "Running checks. 2 minutes left", mode === "copyright" ? "Checks complete. Copyright claim found." : "Checks complete. No issues found."];
  if (mode === "limit") setTimeout(() => (q(".error-short").textContent = "Daily upload limit reached"), 3000);
  else say.forEach((s, k) => setTimeout(() => (q(".progress-label").textContent = s), 6000 * (k + 1)));
  q("#done-button").onclick = () => { fetch("/done", { method: "POST", body: JSON.stringify({ title: q("#title-textarea #textbox").textContent, description: q("#description-textarea #textbox").textContent, kids: kids().getAttribute("name").split("KIDS_")[1], seen: q("#three [aria-checked=true]")?.getAttribute("name"), at: q(".progress-label").textContent }) });
    q("ytcp-uploads-dialog").remove(); document.body.insertAdjacentHTML("beforeend", "<ytcp-video-share-dialog style='display:block'><b>Video published</b></ytcp-video-share-dialog>"); };
}
</script>"""


HERE = b"""<!doctype html><title>Studio</title><h1>Clock</h1><script>
const f = document.createElement("iframe"); document.body.append(f);
fetch("/here", {method: "POST", body: JSON.stringify([Intl.DateTimeFormat().resolvedOptions().timeZone, new Date(1798200000000).getHours(), navigator.languages.join(), f.contentWindow.Intl.DateTimeFormat().resolvedOptions().timeZone])});
</script>"""
here = []


asked = []


class Site(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_GET(self):
        asked.append(self.path)
        self.send_response(200); self.send_header("Content-Type", "text/html"); self.end_headers(); self.wfile.write(HERE if "clock" in self.path else ("<!doctype html><title>Studio</title><body>" + FORM).encode() if "studio-" in self.path else PAGE)

    def do_POST(self):
        b = self.rfile.read(int(self.headers["Content-Length"]))
        if self.path == "/done": done.append(json.loads(b))
        elif self.path == "/here": here.append(json.loads(b) + [self.headers["Accept-Language"]])
        else: got.append((self.path, len(b), hashlib.sha256(b).hexdigest()))
        self.send_response(200); self.end_headers()


def adb(*a, ok=True): return subprocess.run(["adb", *a], check=ok, capture_output=True, text=True).stdout
def shot(n): (SHOTS / f"{n}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def check(what, good):
    print("ok  " if good else "FAIL", what, flush=True)
    if not good:
        shot("failed"); print(re.findall(r'text="([^"]+)"', words())); print(adb("logcat", "-d", "-s", "Studio:*", "AndroidRuntime:E", "GeckoConsole:*")[-6000:]); raise SystemExit(1)


def wait(n, secs=60):
    end = time.time() + secs
    while time.time() < end and len(got) < n: time.sleep(0.5)
    return len(got) >= n


def tap(text, secs=25):
    end = time.time() + secs
    while time.time() < end:
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", ok=False)
        m = re.search(r'text="[^"]*%s[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), adb("shell", "cat", "/sdcard/ui.xml", ok=False))
        if m:
            x1, y1, x2, y2 = map(int, m.groups()); adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); time.sleep(1); return True
        time.sleep(1)
    return False


http.server.ThreadingHTTPServer.allow_reuse_address = True
threading.Thread(target=http.server.ThreadingHTTPServer(("", 8000), Site).serve_forever, daemon=True).start()
subprocess.run("ffmpeg -v error -y -f lavfi -i testsrc2=s=1080x1920:d=8 -b:v 20M 'Office clip.mp4'", shell=True, check=True)
raw = Path("Office clip.mp4").read_bytes(); want = hashlib.sha256(raw).hexdigest(); print("video", len(raw))
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1"); time.sleep(40)
for n in (1, 2): adb("install", "-r", "-g", f"apk/app-office{n}-x86-debug.apk")
def words(): adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", ok=False); return adb("shell", "cat", "/sdcard/ui.xml", ok=False)
def see(text, secs=60):
    end = time.time() + secs
    while time.time() < end:
        if text in words(): return True
        time.sleep(1)
    return False
for n in (1, 2):
    adb("shell", "am", "start", "-W", "-n", f"{APP}{n}/com.naimat.studio.MainActivity")
    check(f"Studio {n} asks for the internet first", see("Which internet"))
    if n == 1: shot("setup")
    tap("Phone internet"); tap("Continue"); check(f"Studio {n}: Google's sign-in with the phone's internet", see("Sign in", 90)); shot(f"office{n}")
adb("push", "Office clip.mp4", "/sdcard/Movies/Office clip.mp4")
adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", ok=False); time.sleep(4)
row = adb("shell", "content", "query", "--uri", "content://media/external/video/media", "--projection", "_id:_display_name"); print(row)
uri = "content://media/external/video/media/" + re.search(r"_id=(\d+), _display_name=Office clip", row)[1]
grant = ("-d", uri, "--grant-read-uri-permission")
send = ("shell", "am", "start", "-W", "-n", f"{APP}1/com.naimat.studio.MainActivity", "-a", "android.intent.action.SEND", *grant, "-t", "video/mp4", "--eu", "android.intent.extra.STREAM", uri)

adb("shell", "am", "force-stop", APP + "1")
adb(*send, "--es", "check", "http://10.0.2.2:8000")
check("a shared video goes in without a touch", wait(1)); time.sleep(1); shot("shared")
check("every byte and the name arrived", got[0][2] == want and "Office%20clip.mp4" in got[0][0])
time.sleep(5); check("only once", len(got) == 1)
adb(*send)
check("a second video, while the app is open", wait(2) and got[1][2] == want)

adb("shell", "am", "force-stop", APP + "1")
adb("shell", "am", "start", "-W", "-n", f"{APP}1/com.naimat.studio.MainActivity", "--es", "check", "http://10.0.2.2:8000"); time.sleep(12)
check("no video shared: nothing is pressed", len(got) == 2); shot("byhand")
check("the page's own button is there", tap("Select files"))
check("the phone's file list opens", tap("Office clip"))
check("a video chosen by hand goes in", wait(3) and got[2][2] == want); shot("chosen")
for name, path in ("Shorts", "/videos/short"), ("Stats", "/analytics/tab-overview/period-default"), ("Videos", "/videos/upload"):
    asked.clear(); tap(name + '"'); time.sleep(4); check(f"{name} opens its page at one tap: {asked[:1]}", path in asked); shot("tab-" + name.lower())

# ---- the page's clock and language are those of the proxy's town
adb("shell", "am", "force-stop", APP + "1"); adb("shell", "am", "start", "-W", "-n", f"{APP}1/com.naimat.studio.MainActivity", "--es", "check", "http://10.0.2.2:8000/clock", "--es", "zone", "Asia/Tokyo")
end = time.time() + 40
while time.time() < end and not here: time.sleep(1)
check(f"clock and language as told: {here}", here and here[0][0] == here[0][3] == "Asia/Tokyo" and here[0][1] == 21 and here[0][2].startswith("en-GB") and here[0][4].startswith("en-GB"))

# ---- filled in and published by itself, in a copy of Studio's upload pages
def order(mode, wait_for, secs=90, n=1):
    adb("shell", "am", "force-stop", f"{APP}{n}"); adb("logcat", "-c")
    adb("shell", " ".join(["am start -W -n", f"{APP}{n}/com.naimat.studio.MainActivity", "-a android.intent.action.SEND -d", uri, "--grant-read-uri-permission -t video/mp4 --eu android.intent.extra.STREAM", uri,
        "--es check http://10.0.2.2:8000/studio-" + mode if mode else "", "--es title 'Entrance lighting ideas'", "--es description 'Warm step lights #lighting'"]))
    end = time.time() + secs
    while time.time() < end:
        o = adb("logcat", "-d", "-v", "raw", "-s", "Studio:I"); m = re.search(r"(shared|look|failed|login): .*", o)
        if m: return m[0], o
        time.sleep(1)
    return "nothing", adb("logcat", "-d", "-v", "raw", "-s", "Studio:I")
r, o = order("ok", 1); print(o); d = done[-1] if done else {}
check(f"published by itself: {r}", r.startswith("shared") and len(done) == 1)
check(f"title, description, kids and Public are right: {d}", d.get("title") == "Entrance lighting ideas" and d.get("description") == "Warm step lights #lighting" and d.get("kids") == "NOT_MFK" and d.get("seen") == "PUBLIC" and d.get("at") == "Checks complete. No issues found."); shot("published")
r, o = order("copyright", 1); check(f"a copyright problem is not published: {r}", r.startswith("failed") and "opyright" in r and len(done) == 1)
r, o = order("limit", 1); check(f"the daily limit is told: {r}", r.startswith("failed") and "limit" in r and len(done) == 1)

r, o = order("", 1, n=2); check(f"a signed-out Studio says so: {r}", r == "login: Studio 2 is signed out")

# ---- MultiFace and Studio together, both with one key as in the office
import glob, os
sdk = sorted(glob.glob(os.environ["ANDROID_HOME"] + "/build-tools/*"))[-1]
subprocess.run("keytool -genkeypair -keystore k.p12 -storetype PKCS12 -storepass android -alias a -keyalg RSA -keysize 2048 -validity 99 -dname CN=t", shell=True, check=True)
for src, to in (("apk/app-office2-x86-debug.apk", "s2.apk"), (glob.glob("multiface/apk/debug/MultiFace-*-debug.apk")[0], "mf.apk")):
    subprocess.run([sdk + "/apksigner", "sign", "--ks", "k.p12", "--ks-pass", "pass:android", "--out", to, src], check=True)
MF = "com.naimat.multiface.save"; S2 = APP + "2"
adb("uninstall", S2); adb("install", "-g", "s2.apk"); adb("install", "-g", "mf.apk")
adb("shell", "am", "start", "-W", "-n", f"{S2}/com.naimat.studio.MainActivity"); see("Which internet"); tap("Phone internet"); tap("Continue"); see("Sign in", 90)
adb("shell", "am", "force-stop", S2); adb("shell", "am", "start", "-W", "-n", f"{S2}/com.naimat.studio.MainActivity", "--es", "check", "http://10.0.2.2:8000/studio-ok"); time.sleep(8)
entry = lambda n: {"id": f"e{n}", "post": f"instagram:DAbcdef123{n}", "made": time.time() * 1000 - n * 1000, "account": "instagram:officebrand", "at": 9 - n, "bytes": 1, "video": True, "titles": [f"Garden path lights {n}"], "description": "Soft light on stone.\nSecond line", "hashtags": ["#garden"], "caption": "x", "ai": "ok", "media": [{"uri": "content://com.naimat.multiface.save.files/office.mp4", "mime": "video/mp4", "width": 1080, "height": 1920}]}
data = {"made": 220, "entries": [entry(1), entry(2)], "settings": {"autopilot": "1"}, "offices": [{"id": "o1", "name": "Client Ali", "sources": ["instagram:officebrand"], "started": True, "yt": S2, "fb": "", "page": "", "kids": "no", "auto": True, "ytDay": 1}]}
Path("data.json").write_text(json.dumps(data)); adb("push", "data.json", "/data/local/tmp/data.json"); adb("shell", f"chmod 644 /data/local/tmp/data.json; run-as {MF} mkdir -p files; run-as {MF} cp /data/local/tmp/data.json files/data.json")
adb("push", "Office clip.mp4", "/data/local/tmp/office.mp4"); adb("shell", f"chmod 644 /data/local/tmp/office.mp4; run-as {MF} mkdir -p files/videos; run-as {MF} cp /data/local/tmp/office.mp4 files/videos/office.mp4")
kept = lambda: json.loads(adb("shell", "run-as", MF, "cat", "files/data.json"))
n = len(done)
adb("shell", f"am start -W -n {MF}/.MainActivity"); adb("shell", "locksettings", "set-disabled", "true")
adb("shell", "settings", "put", "secure", "enabled_accessibility_services", f"{MF}/{MF}.Poster"); adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
end = time.time() + 150
while time.time() < end:
    now = [(x["state"], x.get("text")) for x in kept().get("sends", [])]
    if now and now[0][0] not in ("running", "waiting"): break
    time.sleep(1)
time.sleep(3); shot("together"); print("     bad", re.findall(r'"(?:bad|aside|places|stopped)":\{[^}]*\}', adb("shell", "run-as", MF, "cat", "files/data.json")))
check(f"MultiFace had Studio publish it without a hand: {now}", bool(now) and now[0][0] == "shared" and len(done) == n + 1)
time.sleep(5); check("Studio closed itself after publishing", not adb("shell", "pidof", S2, ok=False).strip())
check("MultiFace knows its state without opening it", "Client Ali" in adb("shell", "run-as", S2, "cat", "shared_prefs/studio.xml", ok=False))
stranger = subprocess.run(["adb", "shell", "content", "call", "--uri", f"content://{S2}.talk", "--method", "status"], capture_output=True, text=True); check("nobody else gets an answer", "Not for this app" in stranger.stdout + stranger.stderr and "signed" not in stranger.stdout)
check(f"the newest video, with its words: {done[-1]}", done[-1]["title"] == "Garden path lights 1" and "Soft light on stone." in done[-1]["description"] and "#garden" in done[-1]["description"])
time.sleep(30); check("one was wanted, so one was published", len(done) == n + 1)
adb("shell", "settings", "put", "secure", "accessibility_enabled", "0"); adb("uninstall", MF)

# ---- the proxy, on the build that the office gets
wanted, seen, up = "Basic " + base64.b64encode(b"client:p+a:ss").decode(), [], True
def pipe(a, b):
    try:
        while d := a.recv(65536): b.sendall(d)
    except OSError: pass
    for x in (a, b):
        try: x.close()
        except OSError: pass
def serve(c, socks):
    try:
        if not up: return c.close()
        if socks:
            c.recv(2 + 1); c.sendall(b"\5\2"); d = c.recv(200)
            if d != b"\1\6client\6p+a:ss": seen.append("bad password"); return c.close()
            c.sendall(b"\1\0"); d = c.recv(400); host = d[5:5 + d[4]].decode(); port = int.from_bytes(d[5 + d[4]:7 + d[4]], "big"); yes = b"\5\0\0\1" + bytes(6)
        else:
            h = b""
            while b"\r\n\r\n" not in h:
                d = c.recv(4096)
                if not d: return c.close()
                h += d
            if not h.startswith(b"CONNECT ") or wanted.encode() not in h:
                seen.append("bad password"); c.sendall(b"HTTP/1.1 407 No\r\n\r\n"); return c.close()
            host, port = h.split()[1].decode().rsplit(":", 1); yes = b"HTTP/1.1 200 OK\r\n\r\n"
        o = socket.create_connection((host, int(port)), 15); seen.append(host); c.sendall(yes)
        threading.Thread(target=pipe, args=(c, o), daemon=True).start(); pipe(o, c)
    except OSError: c.close()
def listen(port, socks):
    s = socket.create_server(("", port))
    while True: c, _ = s.accept(); threading.Thread(target=serve, args=(c, socks), daemon=True).start()
for port, kind in (8888, False), (8889, True): threading.Thread(target=listen, args=(port, kind), daemon=True).start()
adb("root", ok=False); time.sleep(4); adb("wait-for-device")
adb("install", "-r", "apk/app-office3-x86-signed.apk")
uid = re.search(r"userId=(\d+)", adb("shell", "dumpsys", "package", APP + "3"))[1]
for t, own in ("iptables", ["!", "-d", "10.0.2.2/32"]), ("ip6tables", []):
    adb("shell", t, "-I", "OUTPUT", "-m", "owner", "--uid-owner", uid, *own, "!", "-o", "lo", "-m", "comment", "--comment", "leak")
def leaks():
    out = "".join(adb("shell", t, "-nvxL", "OUTPUT") for t in ("iptables", "ip6tables"))
    rows = [l.split() for l in out.splitlines() if "leak" in l]; assert len(rows) == 2, out
    return sum(int(r[0]) for r in rows)
def fill(line):
    m = re.search(r'text="host:port:user:password"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', words()) or re.search(r'text="[^"]*10.0.2.2[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', words())
    a, b, c, d = map(int, m.groups()); adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2)); time.sleep(1)
    adb("shell", "input keyevent KEYCODE_MOVE_END; input keyevent " + " ".join(["67"] * 60)); adb("shell", "input", "text", line); time.sleep(1)
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"): adb("shell", "input", "keyevent", "4"); time.sleep(2)
adb("shell", "am", "start", "-W", "-n", f"{APP}3/com.naimat.studio.MainActivity"); see("Which internet"); tap("Proxy only")
check("no sign-in before a test", see("Test the proxy first"))
fill("10.0.2.2:8888:client:wrong"); tap('Test the proxy"'); check("a wrong password is told", see("does not work", 60))
fill("10.0.2.2:8888:client:p+a:ss"); tap('Test the proxy"'); check("the right one works and names its country", see(", works", 60)); print("     ", re.findall(r'text="([^"]*, works[^"]*)"', words())); check("with its time zone", re.search(r"works.{1,9}Time zone [A-Z]", words()))
seen.clear(); tap("Continue"); check("Google's sign-in opens", see("Sign in", 120))
time.sleep(8); print("     ", sorted(set(seen)))
check("it came through the proxy", any("google" in h or "youtube" in h for h in seen)); check(f"nothing went around the proxy: {leaks()} packets", leaks() == 0)
up = False
adb("shell", "am", "force-stop", APP + "3"); adb("shell", "am", "start", "-W", "-n", f"{APP}3/com.naimat.studio.MainActivity")
check("proxy down: the account is offline", see("this account is offline", 90)); check(f"still nothing around it: {leaks()} packets", leaks() == 0)
adb("shell", "am", "start", "-W", "-n", f"{APP}3/com.naimat.studio.MainActivity", "-a", "android.intent.action.SEND", *grant, "-t", "video/mp4", "--eu", "android.intent.extra.STREAM", uri); time.sleep(15)
check("a shared video does not open a way out", leaks() == 0 and "Sign in" not in words())
up = True; tap("Try again"); check("proxy back: it opens again", see("Sign in", 120) and leaks() == 0)
adb("shell", "pm", "clear", APP + "3"); adb("shell", "am", "start", "-W", "-n", f"{APP}3/com.naimat.studio.MainActivity"); see("Which internet"); tap("Proxy only"); time.sleep(1)
fill("10.0.2.2:8889:client:p+a:ss"); tap('Test the proxy"'); check("a SOCKS5 proxy works too", see(", works", 60)); tap("Continue"); check("and opens Google's sign-in", see("Sign in", 120) and leaks() == 0)
log = adb("logcat", "-d", "-s", "AndroidRuntime:E"); check("no crash", "Process: com.naimat" not in log)
print("PHONE OK")
