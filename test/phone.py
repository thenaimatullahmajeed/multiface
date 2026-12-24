"""The helper on a real Android against a copy of Facebook's screens."""
import re, subprocess, sys, time
from pathlib import Path
SHOTS = Path("shots"); SHOTS.mkdir(exist_ok=True)
ME, FB = "com.naimat.multiface.auto", "com.facebook.katanb"
def adb(*a, ok=True): return subprocess.run(["adb", *a], check=ok, capture_output=True, text=True).stdout
def shot(n): (SHOTS / f"{n}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def log(tag): return adb("logcat", "-d", "-v", "raw", "-s", f"{tag}:I")
def check(what, good):
    print("ok  " if good else "FAIL", what, flush=True)
    if not good:
        shot("failed"); print(log("MultiFaceAuto")[-5000:], log("FaceCopy"), adb("logcat", "-d", "-s", "AndroidRuntime:E")[-3000:]); raise SystemExit(1)
def result(secs=60):
    end = time.time() + secs
    while time.time() < end:
        m = re.findall(r"Result: (.*)", log("MultiFaceAuto")); m = [x for x in m if not x.startswith("Waiting")]
        if m: return m[-1]
        time.sleep(1)
    return "nothing"
adb("install", "-g", "out/auto-debug.apk"); adb("install", "out/mock.apk")
adb("shell", "settings", "put", "secure", "enabled_accessibility_services", f"{ME}/{ME}.Poster")
adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
adb("shell", "settings", "put", "system", "screen_off_timeout", "15000")
subprocess.run("ffmpeg -v error -y -f lavfi -i testsrc2=s=540x960:d=3 v.mp4", shell=True, check=True)
adb("push", "v.mp4", "/sdcard/Movies/v.mp4"); adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", ok=False); time.sleep(3)
vid = re.search(r"_id=(\d+), _display_name=v.mp4", adb("shell", "content", "query", "--uri", "content://media/external/video/media", "--projection", "_id:_display_name"))[1]
CAP = "Warm step lights and a glowing entrance.\n\n#lighting #homedesign"
def run(mode, page="Viral V Video", minutes=0, wait=70):
    adb("shell", "am", "force-stop", FB); adb("shell", "am", "start", "-W", "-n", f"{FB}/.Post", "--es", "mode", mode); time.sleep(1); adb("logcat", "-c")
    adb("shell", f"am start -W -n {ME}/.MainActivity --es app {FB} --es page '{page}' --es caption '{CAP}' --es video content://media/external/video/media/{vid} -d content://media/external/video/media/{vid} --grant-read-uri-permission --ei minutes {minutes}")
    return result(wait)
adb("shell", "am", "start", "-W", "-n", f"{ME}/.MainActivity"); time.sleep(3); shot("1-start")
r = run("ok"); f = log("FaceCopy")
check(f"posted: {r}", r.startswith("Shared") and f.count("SHARED") == 1)
check("through Feed, with the video", "opened 1 as .Feed" in f and re.search(r"video [1-9]\d{3}", f))
check("the whole caption arrived", "caption Warm step lights and a glowing entrance.  #lighting #homedesign" in f)
time.sleep(1); shot("2-done")
r = run("wrongpage"); check(f"another Page: {r}", r.startswith("Not posted") and "SHARED" not in log("FaceCopy"))
r = run("boost"); check(f"Boost on: {r}", r.startswith("Not posted") and "SHARED" not in log("FaceCopy"))
r = run("strange_once", wait=100); f = log("FaceCopy"); check(f"unknown screen once: {r}", r.startswith("Shared") and "opened 2" in f and f.count("SHARED") == 1)
r = run("strange", wait=120); f = log("FaceCopy"); check(f"unknown screen always: {r}", r.startswith("Did not work") and "opened 3" not in f and "SHARED" not in f)
r = run("hang", wait=230); f = log("FaceCopy"); check(f"Facebook hangs after Share now: {r}", r.startswith("Look at the Page") and f.count("SHARED") == 1)
check("the screen stayed on all the time", "mWakefulness=Awake" in adb("shell", "dumpsys", "power"))
def go(mode):
    adb("shell", "am", "force-stop", FB); adb("shell", "am", "start", "-W", "-n", f"{FB}/.Post", "--es", "mode", mode); time.sleep(1); adb("logcat", "-c")
    adb("shell", f"am start -W -n {ME}/.MainActivity --es app {FB} --es page 'Viral V Video' --es caption '{CAP}' --es video content://media/external/video/media/{vid} -d content://media/external/video/media/{vid} --grant-read-uri-permission")
def upto(text, secs=40):
    end = time.time() + secs
    while time.time() < end and text not in log("MultiFaceAuto"): time.sleep(0.2)
    return text in log("MultiFaceAuto")
def shared(): return log("FaceCopy").count("SHARED")
go("ok"); upto("Waiting for Share now"); adb("shell", "svc", "wifi", "disable"); adb("shell", "svc", "data", "disable")
check("the internet goes: it waits", upto("No internet") and result(25) == "nothing" and shared() == 0); shot("4-offline")
adb("shell", "svc", "wifi", "enable"); adb("shell", "svc", "data", "enable")
r = result(90); check(f"the internet is back: {r}", r.startswith("Shared") and shared() == 1 and "opened 2" not in log("FaceCopy"))
go("strange_once"); upto("Opening Facebook"); time.sleep(3); adb("shell", "am", "start", "-n", f"{ME}/.MainActivity", "--ez", "pause", "true")
check("paused: nothing moves", upto("Paused") and result(40) == "nothing" and shared() == 0)
adb("shell", "am", "start", "-n", f"{ME}/.MainActivity", "--ez", "pause", "false")
r = result(100); check(f"resumed: {r}", r.startswith("Shared") and shared() == 1)
adb("root", ok=False); time.sleep(4); adb("wait-for-device")
def kill():
    old = adb("shell", "pidof", ME, ok=False).strip(); adb("shell", "kill", "-9", old); time.sleep(0.5)
    assert adb("shell", "pidof", ME, ok=False).strip() != old, "it was not ended"
go("ok"); upto("Caption written"); kill()
r = result(90); check(f"ended in the middle, started by itself: {r}", "Started again" in log("MultiFaceAuto") and r.startswith("Shared") and shared() == 1)
go("hang"); upto("Pressed: Share now"); time.sleep(1); kill()
r = result(60); time.sleep(10); check(f"ended right after Share now: {r}", r.startswith("Look at the Page") and shared() == 1 and "opened 2" not in log("FaceCopy"))
r = run("ok", minutes=1, wait=15); check("the team is told first", r == "nothing" and "SHARED" not in log("FaceCopy")); adb("shell", "cmd", "statusbar", "expand-notifications"); time.sleep(2); shot("3-team"); adb("shell", "cmd", "statusbar", "collapse")
r = result(110); check(f"nobody answered, so it posted: {r}", r.startswith("Shared"))
check("no crash", "FATAL" not in adb("logcat", "-d", "-s", "AndroidRuntime:E"))
print("PHONE OK")
