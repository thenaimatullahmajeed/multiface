"""End-to-end check of the click-to-send flow in a real Chrome.

The real app code (local server, cleaning, record) runs from the ignored test
`serve_for_browser_check`; the four websites are small local copies. Usage:
  python3 scripts/multiface-click-check.py [screenshot folder]
Needs playwright, ffmpeg/ffprobe and openssl.
"""

import http.server, json, os, ssl, subprocess, sys, tempfile, threading, time
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parent.parent
SHOTS = Path(sys.argv[1]) if len(sys.argv) > 1 else None
TMP = Path(tempfile.mkdtemp(prefix="mf-check-"))
IG, IG2, TT, TT2 = "DAbcdef1234", "DAbcdef5678", "7301234567890123456", "7301234567890123457"
CAPTION = "Fully funded scholarship in Turkey 2027. Apply before 20 February! #scholarship #turkey"
hits = []


def ig_media(code):
    return {
        "code": code, "pk": "31" + str(len(code)) + code[-4:], "user": {"username": "officebrand"},
        "caption": {"text": CAPTION}, "video_duration": 3,
        "video_versions": [{"width": 360, "height": 640, "url": f"https://scontent.cdninstagram.com/v/{code}.mp4"}],
        "image_versions2": {"candidates": [{"url": "https://scontent.cdninstagram.com/v/pic.jpg"}]},
    }


def tt_page(code):
    data = {"__DEFAULT_SCOPE__": {"webapp.video-detail": {"itemInfo": {"itemStruct": {
        "id": code, "desc": CAPTION, "author": {"uniqueId": "officebrand"},
        "video": {"duration": 3, "cover": "https://p16.tiktokcdn.com/pic.jpg",
                  "playAddr": f"https://v16-webapp-prime.tiktok.com/v/{code}.mp4",
                  "bitrateInfo": [{"Bitrate": 9, "CodecType": "h265_hvc1", "PlayAddr": {"UrlList": ["https://v16-webapp-prime.tiktok.com/no"]}},
                                  {"Bitrate": 5, "CodecType": "h264", "PlayAddr": {"UrlList": [f"https://v16-webapp-prime.tiktok.com/v/{code}.mp4"]}}]},
    }}}}}
    return f'<body><script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">{json.dumps(data)}</script><h1>TikTok video</h1>'


TILE = "display:inline-block;width:220px;height:390px;margin:6px;background:linear-gradient(#335,#668)"
STUDIO = """<body><ytcp-uploads-dialog><input type=file><div id=form hidden>
<div id=title-textarea><div id=textbox contenteditable=true style="border:1px solid;width:500px"></div></div>
<div id=description-textarea><div id=textbox contenteditable=true style="border:1px solid;width:500px;min-height:80px"></div></div>
<a href="https://youtu.be/abc123XYZ">https://youtu.be/abc123XYZ</a><button id=publish>Publish</button></div></ytcp-uploads-dialog><script>
const i=document.querySelector('input');i.onchange=()=>{window.got=(window.got||0)+1;window.f=i.files[0];form.hidden=false;
setTimeout(()=>document.querySelector('#title-textarea #textbox').textContent=window.f.name,1100)};
publish.onclick=()=>{document.body.append(Object.assign(document.createElement('ytcp-video-share-dialog'),{textContent:'Video published',style:'display:block'}))}</script>"""
FACEBOOK = """<body><h1>Create reel</h1><input type=file accept="video/*"><br><input placeholder="Add a title" size=60>
<div contenteditable=true role=textbox aria-label="Describe your reel so viewers know" style="border:1px solid;width:500px;min-height:80px"></div>
<script>const i=document.querySelector('input');i.onchange=()=>{window.got=(window.got||0)+1;window.f=i.files[0]}</script>"""


class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def out(self, body, kind="text/html; charset=utf-8", code=200, extra=()):
        body = body if isinstance(body, bytes) else body.encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for k, v in extra:
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        # Groq: answers late, after the video is already in the upload box.
        raw = self.rfile.read(int(self.headers["Content-Length"] or 0))
        if self.path != "/chat/completions":
            return self.out("", code=404)  # Chrome's own calls
        sent = json.loads(raw)
        hits.append("groq " + sent["model"])
        time.sleep(5)
        text = {"titles": ["Turkey Scholarship 2027 for Everyone", "Study Free in Turkey", "Turkey 2027: Apply Now"],
                "youtube_description": "All costs paid.", "facebook_title": "Study in Turkey for free",
                "facebook_description": "All costs paid, on Facebook.", "hashtags": ["#scholarship", "#turkey", "#study"]}
        self.out(json.dumps({"choices": [{"message": {"content": json.dumps(text)}}]}), "application/json")

    def do_GET(self):
        if self.path == "/models":
            return self.out(json.dumps({"data": [{"id": "whisper-large-v3"}, {"id": "openai/gpt-oss-120b"}]}), "application/json")
        host, path = self.headers["Host"].split(":")[0], self.path.split("?")[0]
        hits.append(host + path)
        if path.endswith(".jpg"):
            return self.out((TMP / "pic.jpg").read_bytes(), "image/jpeg")
        if path.endswith(".mp4"):
            if "tiktok" in host:
                # As TikTok: the file is only for its own page.
                if "www.tiktok.com" not in (self.headers.get("Referer") or ""):
                    return self.out("", code=403)
                return self.out((TMP / "in.mp4").read_bytes(), "video/mp4", extra=[
                    ("Access-Control-Allow-Origin", "https://www.tiktok.com"), ("Access-Control-Allow-Credentials", "true")])
            return self.out((TMP / "in.mp4").read_bytes(), "video/mp4")
        if host == "www.instagram.com":
            if path.startswith("/api/v1/media/"):
                return self.out(json.dumps({"items": [ig_media(IG)]}), "application/json")
            if path.startswith("/reel/"):
                code = path.split("/")[2]
                return self.out(f'<body><script type="application/json">{json.dumps({"x": [ig_media(code)]})}</script><h1>Reel</h1>')
            return self.out(f'<body><main>' + "".join(f'<a href="/officebrand/reel/{c}/" style="{TILE}"></a>' for c in (IG, IG2)) + "</main>")
        if host == "www.tiktok.com":
            if "/video/" in path:
                return self.out(tt_page(path.split("/")[-1]))
            return self.out("<body>" + "".join(f'<a href="https://www.tiktok.com/@officebrand/video/{c}" style="{TILE}"></a>' for c in (TT, TT2)))
        if host == "www.youtube.com":
            return self.out("", code=302, extra=[("Location", "https://studio.youtube.com/channel/UC1/videos/upload?d=ud")])
        if host == "studio.youtube.com":
            return self.out(STUDIO)
        if host == "business.facebook.com":
            return self.out(FACEBOOK)
        self.out("", code=404)


def run(*a, **k):
    return subprocess.run(a, check=True, capture_output=True, text=True, **k).stdout


def check(what, ok):
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    if not ok:
        raise SystemExit(1)


# The panels live in closed shadow roots; opened here only for the test.
OPEN = "const a=Element.prototype.attachShadow;Element.prototype.attachShadow=function(o){return a.call(this,{...o,mode:'open'})};\n"
FIND = """(re)=>{for(const h of document.documentElement.children){const r=h.shadowRoot;if(!r)continue;
for(const b of r.querySelectorAll('button')){if(new RegExp(re).test(b.textContent)&&b.offsetParent!==null&&!b.disabled)return b}}return null}"""
TEXT = "()=>[...document.documentElement.children].map(h=>h.shadowRoot?.textContent.split('</style>').pop()||'').join(' ')"


def press(page, re, wait=20):
    until = time.time() + wait
    while time.time() < until:
        el = page.evaluate_handle(FIND, re).as_element()
        if el:
            return el.click()
        page.wait_for_timeout(200)
    raise SystemExit(f"FAIL no button {re}: {page.evaluate(TEXT)[-400:]}")


def until(page, js, wait=40):
    try:
        page.wait_for_function(js, timeout=wait * 1000)
        return True
    except Exception:
        return False


def shot(page, name):
    if SHOTS:
        SHOTS.mkdir(parents=True, exist_ok=True)
        page.screenshot(path=str(SHOTS / f"{name}.png"))


def main():
    run("ffmpeg", "-y", "-f", "lavfi", "-i", "testsrc=s=360x640:d=3", "-f", "lavfi", "-i", "sine=d=3", "-c:v", "libx264",
        "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", "-metadata", "title=SecretTitle", "-metadata", "comment=vid:SecretId",
        "-metadata", "artist=SecretUser", str(TMP / "in.mp4"))
    run("ffmpeg", "-y", "-i", str(TMP / "in.mp4"), "-frames:v", "1", str(TMP / "pic.jpg"))
    run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=x", "-keyout", str(TMP / "k"), "-out", str(TMP / "c"))
    web = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Site)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(TMP / "c", TMP / "k")
    web.socket = ctx.wrap_socket(web.socket, server_side=True)
    threading.Thread(target=web.serve_forever, daemon=True).start()

    groq = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Site)
    threading.Thread(target=groq.serve_forever, daemon=True).start()

    out = TMP / "ext"
    env = {**os.environ, "MF_CHECK_OUT": str(out), "DONUTBROWSER_DATA_ROOT": str(TMP / "data"), "HOME": str(TMP / "home"),
           "MF_CHECK_GROQ": f"http://127.0.0.1:{groq.server_port}", "NO_PROXY": "127.0.0.1", "no_proxy": "127.0.0.1"}
    env.setdefault("CARGO_HOME", str(Path.home() / ".cargo"))
    env.setdefault("RUSTUP_HOME", str(Path.home() / ".rustup"))
    (TMP / "home").mkdir()
    app = subprocess.Popen(["cargo", "test", "-q", "--lib", "serve_for_browser_check", "--", "--ignored", "--nocapture"], cwd=ROOT / "src-tauri", env=env)
    while not out.exists():
        if app.poll() is not None:
            raise SystemExit("FAIL app server did not start")
        time.sleep(0.5)
    time.sleep(0.3)
    src = Path(out.read_text())
    ext = TMP / "extension"
    run("cp", "-r", str(src), str(ext))
    for f in [*ext.glob("source-*.js"), *ext.glob("content-*.js")]:
        f.write_text(OPEN + f.read_text())
    try:
        with sync_playwright() as p:
            b = p.chromium.launch_persistent_context(
                str(TMP / "profile"), executable_path=os.environ.get("CHROME", "/usr/bin/google-chrome"), headless=False,
                ignore_https_errors=True, viewport={"width": 1100, "height": 800},
                args=["--headless=new", "--no-sandbox", "--no-proxy-server", "--ignore-certificate-errors", f"--disable-extensions-except={ext}",
                      f"--load-extension={ext}", f"--host-resolver-rules=MAP *:443 127.0.0.1:{web.server_port}"])
            try:
                flow(b)
                failed = False
            except (SystemExit, Exception) as e:
                failed = True
                print(e)
                for t in b.pages:
                    print(t.url, t.evaluate(TEXT)[-300:])
    finally:
        out.unlink(missing_ok=True)
        app.wait(30)
    if failed:
        print(Path(f"{out}.json").read_text(), hits)
        raise SystemExit(1)
    done(json.loads(Path(f"{out}.json").read_text()))


def upload_tab(b, host, n=1):
    end = time.time() + 20
    while time.time() < end:
        found = [t for t in b.pages if host in t.url]
        if len(found) >= n:
            return found[-1]
        b.pages[0].wait_for_timeout(200)
    raise SystemExit(f"FAIL no {host} tab: {[t.url for t in b.pages]}")


def filled(page, name, yt):
    check(f"{name}: video is in the upload box", until(page, "window.got===1&&window.f.size>1000"))
    if yt:
        ok = until(page, "document.querySelector('#title-textarea #textbox').textContent.startsWith('Turkey Scholarship 2027')&&document.querySelector('#description-textarea #textbox').textContent.includes('#turkey')")
    else:
        ok = until(page, "document.querySelector('[placeholder]').value.startsWith('Study in Turkey')&&document.querySelector('[role=textbox]').textContent.includes('#turkey')")
    check(f"{name}: title and description are filled", ok)
    page.wait_for_timeout(2500)
    check(f"{name}: inserted once only", page.evaluate("window.got") == 1)


def flow(b):
    ig = b.pages[0]
    ig.goto("https://www.instagram.com/officebrand/")
    ig.wait_for_timeout(1500)
    check("Instagram: no buttons until the mouse is on a video", ig.evaluate_handle(FIND, "YouTube").as_element() is None)
    ig.mouse.move(100, 150)
    ig.wait_for_timeout(400)
    shot(ig, "0-hover")
    press(ig, "▶ YouTube")
    check("Instagram: asks once whose account it is", until(ig, f"({TEXT})().includes('on Instagram your office')"))
    shot(ig, "1-instagram-confirm")
    press(ig, "Yes, it is ours")
    yt = upload_tab(b, "studio.youtube.com")
    yt.bring_to_front()
    filled(yt, "Instagram → YouTube", True)
    shot(yt, "2-youtube")
    press(yt, "Study Free in Turkey")
    check("YouTube: one click changes the title", until(yt, "document.querySelector('#title-textarea #textbox').textContent==='Study Free in Turkey'"))
    yt.click("#publish")
    check("YouTube: publish is noticed", until(yt, f"({TEXT})().includes('Published on YouTube')"))
    ig.bring_to_front()
    check("Instagram: the video shows as on YouTube", until(ig, f"({TEXT})().includes('✓ On YouTube')"))
    shot(ig, "3-instagram-after")

    tt = b.new_page()
    tt.goto("https://www.tiktok.com/@officebrand")
    tt.wait_for_timeout(1000)
    tt.mouse.move(100, 150)
    press(tt, "^Both$")
    check("TikTok: is confirmed separately", until(tt, f"({TEXT})().includes('on TikTok your office')"))
    press(tt, "Yes, it is ours")
    yt2 = upload_tab(b, "studio.youtube.com", 2)
    fb = upload_tab(b, "business.facebook.com")
    yt2.bring_to_front()
    filled(yt2, "TikTok → YouTube", True)
    fb.bring_to_front()
    filled(fb, "TikTok → Facebook", False)
    shot(fb, "4-facebook")
    press(fb, "Mark published")
    check("Facebook: mark published", until(fb, f"({TEXT})().includes('Published on Facebook')"))
    tt.bring_to_front()
    tt.wait_for_timeout(1500)
    shot(tt, "5-tiktok-after")


def done(r):
    q = r["view"]["queue"]
    check("two videos on the list, both ready", len(q) == 2 and all(x["stage"] == "ready" and x["checker_ok"] for x in q))
    for x in q:
        tags = run("ffprobe", "-v", "error", "-show_format", "-show_streams", "-of", "json", x["file"])
        check(f"{x['source']}: metadata is gone", "Secret" not in tags and b"Secret" not in Path(x["file"]).read_bytes())
        check(f"{x['source']}: own folder", f"{x['source']}_officebrand" in x["file"])
    check("record has the two publishes", len(r["record"]) == 2)
    print(json.dumps(r["record"], indent=1))


main()
