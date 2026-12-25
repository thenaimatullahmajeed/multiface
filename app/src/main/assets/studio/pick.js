// Tells the app where Studio's own "Select files" button is, only while the app
// holds a video that was just shared. The app then presses it like a finger.
const app = browser.runtime.connectNative("studio");
let timer = 0;
let last = "";

function* all(root) {
  for (const e of root.querySelectorAll("*")) {
    yield e;
    const inner = e.openOrClosedShadowRoot || e.shadowRoot;
    if (inner) yield* all(inner);
  }
}

function button() {
  let picker = null;
  for (const e of all(document)) {
    if (e.localName === "ytcp-uploads-file-picker") picker = e;
  }
  if (!picker) return null;
  const inside = [...all(picker)].concat(
    picker.openOrClosedShadowRoot ? [...all(picker.openOrClosedShadowRoot)] : [],
  );
  const seen = (e) => {
    const r = e.getBoundingClientRect();
    return r.width > 20 && r.height > 12;
  };
  return (
    inside.find((e) => e.id === "select-files-button" && seen(e)) ||
    inside.find((e) => e.localName === "button" && seen(e))
  );
}

function look() {
  const b = button();
  if (!b) return;
  const r = b.getBoundingClientRect();
  const v = window.visualViewport;
  const k = v.scale * window.devicePixelRatio;
  const at = {
    x: (r.left + r.width / 2 - v.offsetLeft) * k,
    y: (r.top + r.height / 2 - v.offsetTop) * k,
  };
  // The window slides in: it counts once it stands still.
  const now = Math.round(at.x) + "," + Math.round(at.y);
  if (now === last) app.postMessage(at);
  last = now;
}

// ---- fills in and publishes the video that MultiFace sent, step by step
let job = null;
let step = "";
let since = 0;
let told = "";
let toldAt = 0;

const shown = (e) => {
  const r = e.getBoundingClientRect();
  return r.width > 0 && r.height > 0 && getComputedStyle(e).visibility !== "hidden";
};
const words = (e) => (e ? e.innerText || e.textContent || "" : "").replace(/\s+/g, " ").trim();
const plain = (s) => s.replace(/\s+/g, "");

function tell(state, text) {
  if (state === "step" && text === told && Date.now() - toldAt < 60000) return;
  told = text;
  toldAt = Date.now();
  app.postMessage({ state, text });
  if (state === "shared" || state === "look" || state === "failed") {
    clearInterval(timer);
    job = null;
  }
}

/** All that is on the page now, looked through once per turn. */
function page() {
  const list = [...all(document)];
  const dialog = list.find((e) => e.localName === "ytcp-uploads-dialog" && [...all(e)].some(shown));
  const inside = dialog ? [...all(dialog)].concat(dialog.openOrClosedShadowRoot ? [...all(dialog.openOrClosedShadowRoot)] : []) : [];
  return {
    dialog,
    box: (id) => {
      const area = inside.find((e) => e.id === id);
      return area && [...all(area)].find((e) => e.id === "textbox" || e.isContentEditable);
    },
    id: (id) => inside.find((e) => e.id === id && shown(e)),
    radio: (name) => inside.find((e) => e.getAttribute("name") === name && shown(e)),
    named: (re) => inside.find((e) => re.test(e.localName + "." + e.className) && shown(e) && words(e)),
    outside: (name) => list.find((e) => e.localName === name && [...all(e)].some(shown)),
  };
}

function write(box, text) {
  box.focus();
  document.execCommand("selectAll");
  text.split("\n").forEach((line, n) => {
    if (n) document.execCommand("insertLineBreak");
    if (line) document.execCommand("insertText", false, line);
    else if (!n) document.execCommand("delete");
  });
}

const off = (e) => e.hasAttribute("disabled") || e.getAttribute("aria-disabled") === "true";
const chosen = (e) => e.getAttribute("aria-checked") === "true" || e.hasAttribute("checked");

function go(name) {
  if (step !== name) {
    step = name;
    since = Date.now();
  }
  return Date.now() - since;
}

function publish() {
  const p = page();
  if (step === "pressed") {
    // From here on nothing is pressed again.
    if (p.outside("ytcp-video-share-dialog") || !p.dialog) return tell("shared", "Published on YouTube");
    if (go("pressed") > 180000) tell("look", "Publish was pressed, but Studio did not confirm it");
    return;
  }
  if (!p.dialog) {
    if (go("open") > 180000) tell("failed", "Studio did not open the upload");
    return;
  }
  const bad = p.named(/error-short|error-area/);
  if (bad) return tell("failed", "Studio says: " + words(bad).slice(0, 160));
  const radio = p.radio("PUBLIC");
  const title = p.box("title-textarea");
  if (!radio && title && shown(title)) {
    if (plain(words(title)) !== plain(job.title)) {
      if (go("title") > 90000) return tell("failed", "The title could not be written");
      tell("step", "Writing the title");
      return write(title, job.title);
    }
    const more = p.box("description-textarea");
    if (more && plain(words(more)) !== plain(job.description)) {
      if (go("description") > 60000) return tell("failed", "The description could not be written");
      tell("step", "Writing the description");
      return write(more, job.description);
    }
    const kids = p.radio(job.kids ? "VIDEO_MADE_FOR_KIDS_MFK" : "VIDEO_MADE_FOR_KIDS_NOT_MFK");
    if (!kids) return go("kids") > 60000 ? tell("failed", "The question about kids was not found") : undefined;
    if (!chosen(kids)) return kids.click();
  }
  if (!radio) {
    const next = p.id("next-button");
    if (next && !off(next)) {
      tell("step", "Going to the last page");
      next.click();
    }
    if (go("next") > 120000) tell("failed", "Studio did not go on to Visibility");
    return;
  }
  if (!chosen(radio)) return radio.click();
  // Published only when every byte is there and Studio's own check is through.
  const line = words(p.named(/progress-label|ytcp-video-upload-progress/));
  if (/uploading|\d\s?%\s*uploaded|waiting|queued/i.test(line) || !line) {
    if (go("upload " + line) > 600000) return tell("failed", "The upload stands still at: " + (line || "no answer"));
    return tell("step", line ? line.slice(0, 80) : "Waiting for the upload");
  }
  if (/copyright|restrict|claim|issues? found|error|fail/i.test(line) && !/no issues/i.test(line)) {
    return tell("failed", "Not published, Studio says: " + line.slice(0, 160));
  }
  if (!/no issues|checks complete/i.test(line) && go("checks") < 1200000) return tell("step", line.slice(0, 80));
  const done = p.id("done-button");
  if (!done || off(done)) return go("done") > 120000 ? tell("failed", "Publish cannot be pressed") : undefined;
  tell("publish", "Publishing");
  go("pressed");
  setTimeout(() => done.click(), 1500);
}

app.onMessage.addListener((m) => {
  clearInterval(timer);
  job = null;
  if (m.look) timer = setInterval(look, 500);
  if (m.publish) {
    job = m.publish;
    step = told = "";
    timer = setInterval(publish, 1200);
  }
});
