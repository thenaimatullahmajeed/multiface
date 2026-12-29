"""The closed rooms on a real Android: two offices with two proxies at the same
time, each with its own door, clock and cookies; nothing gets out beside them."""
import base64, json, re, socket, subprocess, sys, threading, time
from pathlib import Path
APP = "com.naimat.multiface.save"
def adb(*a, ok=False): return subprocess.run(["adb", *a], check=ok, capture_output=True, text=True).stdout
def check(what, good, more=""):
    print("ok  " if good else "FAIL", what, more, flush=True)
    if not good: print(re.sub(r".*(SessionStore|Network request).*\n", "", adb("logcat", "-d", "-s", "Office:*", "AndroidRuntime:E", "GeckoConsole:*"))[-9000:]); print(seen); raise SystemExit(1)
def until(f, secs=60):
    end = time.time() + secs
    while time.time() < end:
        if (r := f()): return r
        time.sleep(1)
    return f()
tubes = []; up = {8881: True, 8882: True}; seen = {8881: [], 8882: []}
def pipe(a, b):
    try:
        while d := a.recv(65536):
            if a in tubes and not up[8881]: break
            b.sendall(d)
    except (OSError, ValueError): pass
    for x in (a, b):
        try: x.close()
        except OSError: pass
def serve(c, port):
    try:
        if not up[port]: return c.close()
        h = b""
        while b"\r\n\r\n" not in h:
            d = c.recv(4096)
            if not d: return c.close()
            h += d
        host, p = h.split()[1].decode().rsplit(":", 1); o = socket.create_connection((host, int(p)), 15); seen[port].append(host); c.sendall(b"HTTP/1.1 200 OK\r\n\r\n"); tubes.extend((c, o)) if port == 8881 else None
        threading.Thread(target=pipe, args=(c, o), daemon=True).start(); pipe(o, c)
    except OSError: c.close()
def listen(port):
    s = socket.create_server(("", port))
    while True: c, _ = s.accept(); threading.Thread(target=serve, args=(c, port), daemon=True).start()
for p in up: threading.Thread(target=listen, args=(p,), daemon=True).start()
time.sleep(40); adb("install", "-r", "-g", sys.argv[1], ok=True); adb("root"); time.sleep(4); adb("wait-for-device")
adb("logcat", "-G", "8M"); uid = re.search(r"(?:userId|appId)=(\d+)", adb("shell", "dumpsys", "package", APP))[1]
for t, own in ("iptables", ["!", "-d", "10.0.2.2/32"]), ("ip6tables", []): adb("shell", t, "-I", "OUTPUT", "-m", "owner", "--uid-owner", uid, *own, "!", "-o", "lo", "-m", "comment", "--comment", "leak")
def leaks():
    rows = [l.split() for t in ("iptables", "ip6tables") for l in adb("shell", t, "-nvxL", "OUTPUT").splitlines() if "leak" in l]; assert len(rows) == 2, rows
    return sum(int(r[0]) for r in rows)
def service(action, **x):
    for _ in range(6):
        # The emulator's own launcher may hang in front of the app.
        if "Not Responding" in adb("shell", "dumpsys", "window"): adb("shell", "am", "force-stop", "com.google.android.apps.nexuslauncher"); time.sleep(3)
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP"); adb("shell", "am", "start", "-n", f"{APP}/.MainActivity"); time.sleep(3)
        r = subprocess.run(["adb", "shell", "am", "startservice", "-n", f"{APP}/.Web", "-a", action, *[y for k, v in x.items() for y in ("--es", k, f"'{v}'")]], capture_output=True, text=True); out = r.stdout + r.stderr
        if "Error" not in out: break
        time.sleep(5)
    print("     >", action, x.get("office", ""), out.strip().replace("\n", " / ")[-160:], flush=True)
def log(p): return re.findall(p, adb("logcat", "-d", "-s", "Office:I"))
adb("shell", "am", "start", "-n", f"{APP}/.MainActivity"); time.sleep(12)
service("seal", a="10.0.2.2:8881", b="10.0.2.2:8882")
s = until(lambda: log(r"sealed (\S+) (\S+)")); check("the engine's part starts", s)
rooms = [{"id": "o1abc", "name": "Nord", "net": "proxy", "proxy": s[0][0], "country": "US", "zone": "Europe/Oslo"}, {"id": "o2def", "name": "Casa", "net": "proxy", "proxy": s[0][1], "country": "US", "zone": "Asia/Tokyo"}, {"id": "o3ghi", "name": "Phone", "net": "direct"}, {"id": "o4bad", "name": "Broken", "net": "proxy", "proxy": "xx", "country": "US", "zone": ""}]
Path("rooms.json").write_text(json.dumps(rooms)); adb("push", "rooms.json", "/data/local/tmp/rooms.json"); adb("shell", f"chmod 644 /data/local/tmp/rooms.json; run-as {APP} cp /data/local/tmp/rooms.json files/rooms.json")
service("probe", office="o1abc", url="https://example.com/"); service("probe", office="o2def", url="https://example.org/")
a = until(lambda: log(r"probe o1abc: (.*)"), 120); b = until(lambda: log(r"probe o2def: (.*)"), 120); print("    ", a, "\n    ", b)
check("both pages open at the same time", a and b)
check("each through its own proxy", "example.com" in seen[8881] and "example.org" in seen[8882] and "example.org" not in seen[8881] and "example.com" not in seen[8882], str(seen))
check(f"nothing beside them: {leaks()} packets", leaks() == 0)
check("no direct calls", "| undefined |" in a[0] and "| undefined |" in b[0])
A, B = a[0].split(" | "), b[0].split(" | ")
print("     clocks", A[1:5], B[1:5])
check("each has the clock of its country", A[1] == "Europe/Oslo" and B[1] == "Asia/Tokyo")
service("probe", office="o1abc", url="https://example.com/?2"); a = until(lambda: len(x := log(r"probe o1abc: (.*)")) > 1 and x, 60); check("its cookie is there again", "seen=1" in a[-1])
service("probe", office="o2def", url="https://example.com/?3"); b = until(lambda: len(x := log(r"probe o2def: (.*)")) > 1 and x, 60); check("and not in the other office", "seen=1" not in b[-1])
service("probe", office="o4bad", url="https://example.com/"); check("a room without a good proxy stays shut", until(lambda: log(r"error o4bad.*"), 60) and not log("probe o4bad"))
up[8881] = False
for t in tubes:
    try: t.shutdown(socket.SHUT_RDWR)
    except OSError: pass
time.sleep(3); service("probe", office="o1abc", url="https://example.com/?4"); check("proxy gone: its page does not open", until(lambda: log(r"error o1abc.*"), 60)); check(f"and nothing goes around it: {leaks()} packets", leaks() == 0)
print("     memory", re.findall(r"([\d,]+)K: (\S*multiface\S*)", adb("shell", "dumpsys", "meminfo"))[:14])
log_ = adb("logcat", "-d", "-s", "AndroidRuntime:E"); check("no crash", APP not in log_)
print("ROOMS OK")
