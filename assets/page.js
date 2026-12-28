// Runs inside TikTok's page. It keeps Studio at the width it is made for, says
// where its "Select video" button is, and can describe the page for a report.
(function (wide) {
  // Too early: the page has no beginning yet. The app comes again when it is shown.
  if (!document.documentElement) return;
  const w = window;
  const shown = (e) => {
    const r = e.getBoundingClientRect(), s = getComputedStyle(e);
    return r.width > 20 && r.height > 12 && s.visibility !== "hidden" && s.display !== "none";
  };
  const words = (e) => (e.innerText || e.textContent || "").replace(/\s+/g, " ").trim();
  w.__wide = wide;
  const size = () => {
    let m = document.querySelector("meta[name=viewport]");
    if (!m && document.head) {
      m = document.createElement("meta");
      m.name = "viewport";
      document.head.append(m);
    }
    const want = w.__wide ? "width=" + w.__wide : "width=device-width, initial-scale=1";
    if (m && m.content !== want) m.content = want;
  };
  size();
  if (w.__office) return w.__office.size();
  let last = "", tries = 0, wrote = 0;
  const norm = (t) => t.replace(/[\u200B-\u200D\uFEFF\s]+/g, "").toLowerCase();
  /** The middle of an element in the view's own pixels; "" until it stands still and nothing lies over it. */
  const spot = (b) => {
    let r = b.getBoundingClientRect();
    // The phone may have zoomed into the caption: the button has to stand in the part that is seen.
    const v = visualViewport, k = v.scale * devicePixelRatio, x = r.left + r.width / 2 - v.offsetLeft, y = r.top + r.height / 2 - v.offsetTop;
    if (x < 4 || y < 4 || x > v.width - 4 || y > v.height - 4) {
      b.scrollIntoView({ block: "center", inline: "center" });
      r = b.getBoundingClientRect();
    }
    const at = Math.round((r.left + r.width / 2 - v.offsetLeft) * k) + "," + Math.round((r.top + r.height / 2 - v.offsetTop) * k);
    const still = at === last;
    last = at;
    return still ? at : "";
  };
  const over = (b) => {
    const r = b.getBoundingClientRect(), e = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
    return e && !b.contains(e) && !e.contains(b) ? e : null;
  };
  const presses = (from) => [...from.querySelectorAll("button, [role=button]")].filter(shown);
  const dialog = () => [...document.querySelectorAll("[role=dialog], [role=alertdialog], [class*=modal-content i], [class*=joyride__tooltip i]")].filter((e) => shown(e) && !e.querySelector("[contenteditable=true], input[type=file]")).pop();
  const write = (box, text) => {
    box.focus();
    const s = getSelection(), r = document.createRange();
    r.selectNodeContents(box);
    s.removeAllRanges();
    s.addRange(r);
    const way = tries++ % 2;
    // The editor sees the selection a moment later, only then the words go in over the old ones.
    setTimeout(() => {
      if (way === 0) return document.execCommand("insertText", false, text);
      const d = new DataTransfer();
      d.setData("text/plain", text);
      box.dispatchEvent(new ClipboardEvent("paste", { clipboardData: d, bubbles: true, cancelable: true }));
    }, 300);
  };
  w.__office = {
    size,
    button() {
      const input = [...document.querySelectorAll("input[type=file]")].find((i) => !i.accept || /video|mp4/i.test(i.accept));
      if (!input) return "";
      let b = null;
      for (let area = input.parentElement; area && !b; area = area.parentElement) {
        const all = [...area.querySelectorAll("button, [role=button]")].filter((e) => shown(e) && !e.disabled);
        b = all.find((e) => /select|choose|upload|video|auswähl|selec|選択/i.test(words(e) + (e.dataset.e2e || "")));
        if (area === document.body) break;
      }
      if (!b && shown(input)) b = input;
      return b ? spot(b) : "";
    },
    /** One look at the page: what to wait for, or what to press. Three lines: state, words, place. */
    post(text, posted) {
      const say = (state, t = "", at = "") => [state, t.replace(/\s+/g, " ").slice(0, 160), at].join("\n");
      const d = dialog(), all = words(document.body);
      const done = /your video (?:has been|is being|was) (?:uploaded|posted|published|processed)|video published|successfully (?:posted|published|uploaded)/i;
      if (posted) {
        if (done.test(all)) return say("shared", "Posted on TikTok");
        // "Continue to post?": a check of TikTok is not through yet, which does not hold the video back.
        const on = d && /continue to post|check(?:s)? .{0,40}(?:not|still|in progress|incomplete)/i.test(words(d)) && presses(d).find((b) => /^(post now|post anyway|continue)$/i.test(words(b)));
        if (on) return say("again", "TikTok asks once more", spot(on));
        if (d && /something went wrong|couldn.t|try again|too many|not allowed|violat/i.test(words(d))) return say("failed", "TikTok says: " + words(d));
        return say("step", "Waiting for TikTok's answer");
      }
      const bad = [...document.querySelectorAll("[role=alert], [class*=toast i], [class*=error i]")].filter(shown).map(words).find((t) => /upload failed|couldn.t upload|unsupported|too (?:large|long|short|many)|something went wrong/i.test(t));
      if (bad) return say("failed", "TikTok says: " + bad);
      const go = document.querySelector("button[data-e2e=post_video_button]") || presses(document).find((b) => /^post$/i.test(words(b)));
      const box = [...document.querySelectorAll("[data-e2e=caption_container] [contenteditable=true], .public-DraftEditor-content, [contenteditable=true]")].find(shown);
      if (d) {
        // Tips and offers in front of the page are closed, never accepted.
        const no = presses(d).find((b) => /^(got it|not now|cancel|skip|close|maybe later|no thanks)$/i.test(words(b)));
        if (no) return say("close", "", spot(no));
      }
      const part = [...document.querySelectorAll("body *")].filter((e) => !e.children.length && shown(e)).map(words).find((t) => /^\d{1,3}(?:\.\d+)?\s?%$/.test(t) && parseFloat(t) < 100);
      if (!box || !go) return say("step", "TikTok takes the video" + (part ? ", " + part : ""));
      if (norm(words(box)) !== norm(text)) {
        if (tries > 7) return say("failed", "The caption could not be written, so nothing was posted");
        if (Date.now() - wrote > 2600) {
          wrote = Date.now();
          write(box, text);
        }
        return say("step", "Writing the caption");
      }
      if (part || /\buploading\b/i.test(all)) return say("step", "TikTok takes the video" + (part ? ", " + part : ""));
      if (go.disabled || go.getAttribute("aria-disabled") === "true" || go.dataset.disabled === "true") return say("step", "TikTok gets the video ready");
      // A list of hashtags may still hang open over the page.
      if (document.activeElement === box) box.blur();
      const lid = over(go);
      if (lid) return say("step", "Something lies over TikTok's Post button: " + words(lid));
      const at = spot(go);
      return at ? say("press", "Pressing Post", at) : say("step", "TikTok gets the video ready");
    },
    /** Names of buttons and boxes, never what was typed into them. */
    report() {
      const out = [location.origin + location.pathname, innerWidth + "x" + innerHeight + " scale " + visualViewport.scale, navigator.userAgent];
      const pick = "button,a,input,textarea,select,video,iframe,[contenteditable],[role],[data-e2e],[aria-label],h1,h2,h3";
      for (const e of document.querySelectorAll(pick)) {
        if (out.length > 1500) break;
        const r = e.getBoundingClientRect();
        if (e.type === "password") continue;
        const a = [...e.attributes].filter((x) => /^(id|class|type|role|name|accept|placeholder|aria-|data-e2e|data-tt|contenteditable)/.test(x.name)).map((x) => x.name + "=" + x.value.slice(0, 60));
        const typed = e.isContentEditable || /^(input|textarea)$/i.test(e.tagName);
        out.push(e.tagName.toLowerCase() + " [" + a.join(" ") + "] " + (typed ? "(box)" : words(e).slice(0, 50)) + (shown(e) ? "" : " (hidden)") + " @" + [r.left, r.top, r.width, r.height].map(Math.round));
      }
      return out.join("\n");
    },
  };
  // TikTok builds its page again and again; the width stays.
  new MutationObserver(size).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ["content"] });
})(__WIDE__);
