"""The app on a real Android: Google's sign-in opens, a shared video goes into
the page without a touch, and so does one chosen by hand. The page here is a
small copy of Studio's upload window that sends back the file it was given."""
import hashlib, http.server, re, subprocess, threading, time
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


class Site(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_GET(self):
        self.send_response(200); self.send_header("Content-Type", "text/html"); self.end_headers(); self.wfile.write(PAGE)

    def do_POST(self):
        b = self.rfile.read(int(self.headers["Content-Length"])); got.append((self.path, len(b), hashlib.sha256(b).hexdigest()))
        self.send_response(200); self.end_headers()


def adb(*a, ok=True): return subprocess.run(["adb", *a], check=ok, capture_output=True, text=True).stdout
def shot(n): (SHOTS / f"{n}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def check(what, good):
    print("ok  " if good else "FAIL", what, flush=True)
    if not good:
        shot("failed"); print(adb("logcat", "-d", "-s", "Studio:*", "AndroidRuntime:E", "GeckoConsole:*")[-6000:]); raise SystemExit(1)


def wait(n, secs=60):
    end = time.time() + secs
    while time.time() < end and len(got) < n: time.sleep(0.5)
    return len(got) >= n


def tap(text, secs=25):
    end = time.time() + secs
    while time.time() < end:
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", ok=False)
        m = re.search(r'text="[^"]*%s[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), adb("shell", "cat", "/sdcard/ui.xml", ok=False))
        if m:
            x1, y1, x2, y2 = map(int, m.groups()); adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); return True
        time.sleep(1)
    return False


http.server.ThreadingHTTPServer.allow_reuse_address = True
threading.Thread(target=http.server.ThreadingHTTPServer(("", 8000), Site).serve_forever, daemon=True).start()
subprocess.run("ffmpeg -v error -y -f lavfi -i testsrc2=s=1080x1920:d=8 -b:v 20M 'Office clip.mp4'", shell=True, check=True)
raw = Path("Office clip.mp4").read_bytes(); want = hashlib.sha256(raw).hexdigest(); print("video", len(raw))
adb("shell", "pm", "disable-user", "--user", "0", "com.google.android.gms", ok=False)
for n in (1, 2): adb("install", "-r", "-g", f"apk/app-office{n}-x86-debug.apk")
for n in (1, 2):
    adb("shell", "am", "start", "-W", "-n", f"{APP}{n}/com.naimat.studio.MainActivity"); time.sleep(30); shot(f"office{n}")
adb("push", "Office clip.mp4", "/sdcard/Movies/Office clip.mp4")
adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", ok=False); time.sleep(4)
row = adb("shell", "content", "query", "--uri", "content://media/external/video/media", "--projection", "_id:_display_name"); print(row)
uri = "content://media/external/video/media/" + re.search(r"_id=(\d+), _display_name=Office clip", row)[1]
send = ("shell", "am", "start", "-W", "-n", f"{APP}1/com.naimat.studio.MainActivity", "-a", "android.intent.action.SEND", "-t", "video/mp4", "--eu", "android.intent.extra.STREAM", uri)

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
log = adb("logcat", "-d", "-s", "AndroidRuntime:E"); check("no crash", "FATAL" not in log)
print("PHONE OK")
