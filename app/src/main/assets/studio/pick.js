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

app.onMessage.addListener((m) => {
  clearInterval(timer);
  if (m.look) timer = setInterval(look, 500);
});
