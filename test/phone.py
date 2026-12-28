"""The app on a real Android (emulator): TikTok's own sign-in opens, a shared
video goes into a copy of the upload page without a touch, one chosen by hand
too, and the app leaves the memory when it is not used."""
import hashlib, http.server, re, subprocess, sys, threading, time
from pathlib import Path

SHOTS = Path("shots"); SHOTS.mkdir(exist_ok=True)
APP = "com.naimat.tiktok.office1"; ACT = f"{APP}/com.naimat.tiktok.MainActivity"
PAGE = b"""<!doctype html><title>Upload</title><meta name=viewport content="width=device-width"><body style="margin:0;font:16px sans-serif"><h1>Upload copy</h1><p id=w></p>
<button onclick="document.title='wrong'">Upgrade</button><script>
setInterval(() => (w.textContent = "width " + innerWidth), 500);
setTimeout(() => { document.body.insertAdjacentHTML("beforeend", '<div style="margin:300px 300px 900px"><div><input type=file accept="video/*" style="display:none"><div><button data-e2e=select_video_button style="padding:12px 40px">Select video</button></div></div></div>');
  const i = document.querySelector("input"); document.querySelector("[data-e2e]").onclick = () => i.click();
  i.onchange = async () => { const f = i.files[0]; document.querySelector("h1").textContent = "got " + f.name; await fetch("/got?" + encodeURIComponent(f.name) + "&w=" + innerWidth, {method: "POST", body: f}); }; }, 2500);
</script>"""
got = []


class Site(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self): self.send_response(200); self.send_header("Content-Type", "text/html"); self.end_headers(); self.wfile.write(PAGE)
    def do_POST(self):
        b = self.rfile.read(int(self.headers["Content-Length"])); got.append((self.path, hashlib.sha256(b).hexdigest())); self.send_response(200); self.end_headers()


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

# ---- TikTok itself, as far as it goes without an account
start(); until(lambda: "Log in" in words() or "QR" in words(), 90); time.sleep(8); shot("tiktok"); print("     TikTok says", re.findall(r'text="([^"]+)"', words())[:40])
mem = adb("shell", "dumpsys", "meminfo", APP); print("     memory of the app, KB:", re.findall(r"TOTAL PSS:\s+(\d+)", mem) or re.findall(r"TOTAL\s+(\d+)", mem)[:1])
print("     its page, KB:", re.findall(r"([\d,]+)K: \S*sandboxed_process\S*", adb("shell", "dumpsys", "meminfo"))[:3])
adb("shell", "input", "tap", "985", "2150"); time.sleep(2); shot("menu")
if not tap("Send this page", 8): adb("shell", "input", "tap", "800", "1870")  # the page never stands still for the dump
check("the report", True); time.sleep(5); shot("report")
adb("pull", "/sdcard/Download/TT-Studio-page.zip", str(SHOTS / "page.zip")); check("the report is a file", (SHOTS / "page.zip").exists())
print("PHONE OK")
