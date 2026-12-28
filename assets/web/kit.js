// What the three site scripts share. The app holds the other end of `app`: it
// presses where it is told, like a finger, and hands over the video.
const app = browser.runtime.connectNative("site");
let job = null;
let timer = 0;
let told = "";
let toldAt = 0;
let step = "";
let since = 0;

const shown = (e) => {
  const r = e.getBoundingClientRect(), s = getComputedStyle(e);
  return r.width > 0 && r.height > 0 && s.visibility !== "hidden" && s.display !== "none";
};
const words = (e) => (e ? e.innerText || e.textContent || "" : "").replace(/\s+/g, " ").trim();
const plain = (s) => s.normalize("NFC").replace(/[\u200B-\u200D\uFEFF\s]+/g, "");
const off = (e) => e.disabled || e.hasAttribute("disabled") || e.getAttribute("aria-disabled") === "true" || e.dataset.disabled === "true";
const presses = (from) => [...from.querySelectorAll("button, [role=button]")].filter(shown);

function tell(state, text) {
  text = String(text || "").replace(/\s+/g, " ").slice(0, 200);
  if (state === "step" && text === told && Date.now() - toldAt < 60000) return;
  told = text;
  toldAt = Date.now();
  app.postMessage({ state, text });
  if (!/^(step|publish)$/.test(state)) {
    clearInterval(timer);
    job = null;
  }
}

/** How long the script has been at this step. */
function go(name) {
  if (step !== name) {
    step = name;
    since = Date.now();
  }
  return Date.now() - since;
}

let spotted = "";
/** Asks for a finger on this element, once it stands still where it can be seen. */
function press(e) {
  let r = e.getBoundingClientRect();
  const v = visualViewport, k = v.scale * devicePixelRatio;
  const x = r.left + r.width / 2 - v.offsetLeft, y = r.top + r.height / 2 - v.offsetTop;
  if (x < 4 || y < 4 || x > v.width - 4 || y > v.height - 4) {
    e.scrollIntoView({ block: "center", inline: "center" });
    r = e.getBoundingClientRect();
  }
  const at = { x: (r.left + r.width / 2 - v.offsetLeft) * k, y: (r.top + r.height / 2 - v.offsetTop) * k };
  const now = Math.round(at.x) + "," + Math.round(at.y);
  const still = now === spotted;
  spotted = now;
  if (still) app.postMessage(at);
  return still;
}

let tries = 0;
/** Puts words into an editor of the site, over what stands there. */
function write(box, text) {
  box.focus();
  const s = getSelection(), r = document.createRange();
  r.selectNodeContents(box);
  s.removeAllRanges();
  s.addRange(r);
  const way = tries++ % 2;
  // The editor sees the selection a moment later; only then the words go in.
  setTimeout(() => {
    if (way) return document.execCommand("insertText", false, text);
    const w = window.wrappedJSObject || window, init = new w.Object(), d = new w.DataTransfer();
    d.setData("text/plain", text);
    init.clipboardData = d;
    init.bubbles = init.cancelable = init.composed = true;
    box.dispatchEvent(new w.ClipboardEvent("paste", init));
  }, 300);
}

/** Names of buttons and boxes for the report; never what was typed into them. */
function report() {
  const out = [location.origin + location.pathname, innerWidth + "x" + innerHeight + " scale " + visualViewport.scale];
  for (const e of document.querySelectorAll("button,a,input,textarea,select,video,iframe,[contenteditable],[role],[data-e2e],[aria-label],h1,h2,h3")) {
    if (out.length > 1200) break;
    if (e.type === "password") continue;
    const r = e.getBoundingClientRect();
    const a = [...e.attributes].filter((x) => /^(id|class|type|role|name|accept|placeholder|aria-|data-e2e|contenteditable)/.test(x.name)).map((x) => x.name + "=" + x.value.slice(0, 60));
    const typed = e.isContentEditable || /^(input|textarea)$/i.test(e.tagName);
    out.push(e.tagName.toLowerCase() + " [" + a.join(" ") + "] " + (typed ? "(box)" : words(e).slice(0, 50)) + (shown(e) ? "" : " (hidden)") + " @" + [r.left, r.top, r.width, r.height].map(Math.round));
  }
  return out.join("\n");
}

/** Each site has two parts: look() finds its file button, publish() fills in and posts. */
function listen(look, publish) {
  app.onMessage.addListener((m) => {
    if (m.report) return app.postMessage({ report: report() });
    clearInterval(timer);
    job = null;
    const safe = (f) => () => {
      try {
        f();
      } catch (e) {
        tell("step", "Looking again: " + e);
      }
    };
    if (m.look) timer = setInterval(safe(look), 700);
    if (m.publish) {
      job = m.publish;
      step = told = "";
      tries = 0;
      timer = setInterval(safe(publish), 1200);
    }
  });
}
