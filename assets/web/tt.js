// TikTok Studio: presses "Select video", writes the caption, waits until TikTok
// has the whole video and presses Post.
if (/^\/login/.test(location.pathname)) tell("login", "TikTok is signed out");

const robot = () => [...document.querySelectorAll("#captcha_container, .captcha_verify_container, .captcha-verify-container, [class*=captcha-verify i]")].some((e) => shown(e) && e.offsetHeight > 40);
const dialog = () => [...document.querySelectorAll("[role=dialog], [role=alertdialog], [class*=modal-content i], [class*=joyride__tooltip i]")].filter((e) => shown(e) && !e.querySelector("[contenteditable=true], input[type=file]")).pop();

function look() {
  if (robot()) return tell("check", "TikTok asks for a check");
  const input = [...document.querySelectorAll("input[type=file]")].find((i) => !i.accept || /video|mp4/i.test(i.accept));
  if (!input) return;
  let b = null;
  for (let area = input.parentElement; area && !b; area = area.parentElement) {
    b = [...area.querySelectorAll("button, [role=button]")].filter((e) => shown(e) && !off(e)).find((e) => /select|choose|upload|video|auswähl|selec|選択/i.test(words(e) + (e.dataset.e2e || "")));
    if (area === document.body) break;
  }
  if (!b && shown(input)) b = input;
  if (b) press(b);
}

function gate() {
  if (!job?.kind) return false;
  if (/^\/login/.test(location.pathname)) return tell("login", "TikTok is signed out"), true;
  return robot() && (tell("check", "TikTok asks for a check"), true);
}

let wrote = 0;
function publish() {
  const d = dialog(), all = words(document.body);
  const done = /your video (?:has been|is being|was) (?:uploaded|posted|published|processed)|video published|successfully (?:posted|published|uploaded)/i;
  if (robot()) return tell(step === "pressed" ? "look" : "check", step === "pressed" ? "Post was pressed, then TikTok asked for a check" : "TikTok asks for a check");
  if (step === "pressed") {
    if (done.test(all) || /\/tiktokstudio\/content/.test(location.pathname)) return tell("shared", "Posted on TikTok");
    // "Continue to post?": a check of TikTok is not through yet, which does not hold the video back.
    const on = d && /continue to post|check(?:s)? .{0,40}(?:not|still|in progress|incomplete)/i.test(words(d)) && presses(d).find((b) => /^(post now|post anyway|continue)$/i.test(words(b)));
    if (on) return press(on);
    if (d && /something went wrong|couldn.t|try again|too many|not allowed|violat/i.test(words(d))) return tell("failed", "TikTok says: " + words(d));
    if (go("pressed") > 150000) return tell("look", "Post was pressed, but TikTok did not confirm it");
    return tell("step", "Waiting for TikTok's answer");
  }
  const bad = [...document.querySelectorAll("[role=alert], [class*=toast i], [class*=error i]")].filter(shown).map(words).find((t) => /upload failed|couldn.t upload|unsupported|too (?:large|long|short|many)|something went wrong/i.test(t));
  if (bad) return tell("failed", "TikTok says: " + bad);
  const post = document.querySelector("button[data-e2e=post_video_button]") || presses(document).find((b) => /^post$/i.test(words(b)));
  const box = [...document.querySelectorAll("[data-e2e=caption_container] [contenteditable=true], .public-DraftEditor-content, [contenteditable=true]")].find(shown);
  if (d) {
    // Tips and offers in front of the page are closed, never accepted.
    const no = presses(d).find((b) => /^(got it|not now|cancel|skip|close|maybe later|no thanks)$/i.test(words(b)));
    if (no) return press(no);
  }
  const part = [...document.querySelectorAll("body *")].filter((e) => !e.children.length && shown(e)).map(words).find((t) => /^\d{1,3}(?:\.\d+)?\s?%$/.test(t) && parseFloat(t) < 100);
  const takes = "TikTok takes the video" + (part ? ", " + part : "");
  if (!box || !post) return go("open") > 180000 ? tell("failed", "TikTok did not take the video") : tell("step", takes);
  if (plain(words(box)).toLowerCase() !== plain(job.caption).toLowerCase()) {
    if (tries > 7) return tell("failed", "The caption could not be written, so nothing was posted");
    if (Date.now() - wrote > 2600) {
      wrote = Date.now();
      write(box, job.caption);
    }
    return tell("step", "Writing the caption");
  }
  if (part || /\buploading\b/i.test(all)) return go("up " + part) > 600000 ? tell("failed", "The upload stands still") : tell("step", takes);
  if (off(post)) return go("ready") > 600000 ? tell("failed", "TikTok does not get the video ready") : tell("step", "TikTok gets the video ready");
  // A list of hashtags may still hang open over the page.
  if (document.activeElement === box) box.blur();
  const r = post.getBoundingClientRect(), over = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
  if (over && !post.contains(over) && !over.contains(post) && go("lid") < 20000) return tell("step", "Something lies over TikTok's Post button");
  if (!job.sure) {
    job.sure = true;
    tell("publish", "Pressing Post");
  }
  if (press(post)) go("pressed");
}

/** Whether everybody can see it, asked at TikTok's public address without any sign-in. */
const outside = async (r) => {
  if (/^(draft|private|scheduled|review|blocked)$/.test(r.state) || !/tiktok\.com$/.test(location.hostname) || !/\/video\/\d+/.test(r.found)) return r.state;
  const x = await fetch("https://www.tiktok.com/oembed?url=" + encodeURIComponent(r.found), { credentials: "omit" });
  return x.ok ? "live" : r.state === "live" ? "review" : r.state;
};

listen(look, publish);
