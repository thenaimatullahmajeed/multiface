// Facebook's own page for reels: hands over the video, goes on with Next,
// writes the caption and presses Publish. Only as the Page of this office.
const NEXT = /^(next|weiter|siguiente|suivant|avanti|avançar|seguinte|volgende|ileri|dalej|næste|neste|nästa|далее|التالي|اگلا|अगला)$/i;
const SEND = /^(publish|post|share|share now|share reel|veröffentlichen|posten|teilen|jetzt teilen|publicar|compartir|publier|partager|pubblica|condividi|compartilhar|publiceren|plaatsen|delen|paylaş|yayınla|opublikuj|udgiv|publiser|publicera|dela|del|опубликовать|поделиться|نشر|مشاركة|شائع کریں|प्रकाशित करें)$/i;
const DONE = /your reel (?:has been|is being|was|is) \w+|reel (?:published|posted|shared)|we.re (?:processing|publishing)|(?:reel|video) (?:wird|wurde) \w+|tu reel se ha/i;
const name = (e) => (e.getAttribute("aria-label") || words(e)).replace(/\s+/g, " ").trim();
const named = (re) => presses(document).filter((e) => re.test(name(e)) || re.test(words(e))).pop();

function gate() {
  if (/^\/(checkpoint|two_step_verification|auth_platform|confirmemail)/.test(location.pathname)) return tell("check", "Facebook asks who you are"), true;
  if (/^\/login/.test(location.pathname) || [...document.querySelectorAll("input[name=pass], #pass")].some(shown)) return tell("login", "Facebook is signed out"), true;
  const said = [...document.querySelectorAll("[role=dialog], [role=alert]")].filter(shown).map(words).find((t) => /temporarily (?:blocked|restricted)|you can.t (?:use|post)|account (?:has been |is )?(?:restricted|suspended|locked)/i.test(t));
  if (said) return tell("check", "Facebook says: " + said), true;
  return false;
}

/** Everything the page calls itself by; the office's Page has to be among it. */
function here(page) {
  const want = plain(page).toLowerCase();
  if (!want) return false;
  if (plain(words(document.body)).toLowerCase().includes(want)) return true;
  return [...document.querySelectorAll("[aria-label], img[alt]")].some((e) => plain((e.getAttribute("aria-label") || "") + "|" + (e.getAttribute("alt") || "")).toLowerCase().includes(want));
}

let opened = Date.now();
let page = "";
function look() {
  if (gate()) return;
  const input = [...document.querySelectorAll("input[type=file]")].find((i) => !i.accept || /video|mp4/i.test(i.accept));
  if (!input) return;
  let b = null;
  for (let area = input.parentElement; area && !b && area !== document.body; area = area.parentElement) {
    b = [...area.querySelectorAll("[role=button], button")].filter((e) => shown(e) && !off(e)).find((e) => !NEXT.test(name(e)) && !SEND.test(name(e)) && !/close|back|cancel|menu|schließen|zurück/i.test(name(e)));
  }
  if (!b && shown(input)) b = input;
  if (b) press(b);
}

let wrote = 0;
function publish() {
  const all = words(document.body);
  if (step === "pressed") {
    if (DONE.test(all) || !/\/reels\/create/.test(location.pathname)) return tell("shared", "Posted on Facebook");
    const d = [...document.querySelectorAll("[role=alertdialog], [role=alert]")].filter(shown).map(words).find((t) => /something went wrong|couldn.t|can.t|try again|not allowed/i.test(t));
    if (d) return tell("look", "Publish was pressed, then Facebook said: " + d);
    if (go("pressed") > 180000) return tell("look", "Publish was pressed, but Facebook did not confirm it");
    return tell("step", "Waiting for Facebook's answer");
  }
  if (gate()) return;
  const bad = [...document.querySelectorAll("[role=alert], [role=alertdialog]")].filter(shown).map(words).find((t) => /can.t (?:upload|be uploaded)|couldn.t|unsupported|too (?:large|long|short)|something went wrong/i.test(t));
  if (bad) return tell("failed", "Facebook says: " + bad);
  // Never as somebody else: the Page has to stand on the screen.
  if (!page) {
    if (!here(job.page)) return go("page") > 45000 ? tell("held", "Facebook does not show the Page " + job.page + ". Open Facebook in this office and switch to it") : tell("step", "Looking for the Page name");
    page = job.page;
  }
  const box = [...document.querySelectorAll("[contenteditable=true][role=textbox], [contenteditable=true], textarea")].filter(shown).find((e) => !/comment|search|kommentar|such/i.test(name(e)));
  const send = named(SEND), next = named(NEXT);
  const part = [...document.querySelectorAll("body *")].filter((e) => !e.children.length && shown(e)).map(words).find((t) => /^\d{1,3}\s?%$/.test(t) && parseFloat(t) < 100);
  if (box && plain(box.value || words(box)).toLowerCase() !== plain(job.caption).toLowerCase()) {
    if (tries > 7) return tell("failed", "The caption could not be written, so nothing was posted");
    if (Date.now() - wrote > 2600) {
      wrote = Date.now();
      write(box, job.caption);
    }
    return tell("step", "Writing the caption");
  }
  if (box && send) {
    if (part || off(send)) return go("up " + part) > 600000 ? tell("failed", "Facebook does not get the video ready") : tell("step", "Facebook takes the video" + (part ? ", " + part : ""));
    if (!job.sure) {
      job.sure = true;
      tell("publish", "Pressing Publish");
    }
    if (press(send)) go("pressed");
    return;
  }
  if (next && !off(next)) {
    tell("step", "Going on with Next");
    if (go("next " + location.pathname) > 240000) return tell("failed", "Facebook did not go on after Next");
    // One press for each page, never twice while the next one slides in.
    if (Date.now() - wrote > 3500 && press(next)) wrote = Date.now();
    return;
  }
  if (go("open") > 300000) return tell("failed", "Facebook did not take the video");
  tell("step", "Facebook takes the video" + (part ? ", " + part : ""));
}

listen(look, publish);
