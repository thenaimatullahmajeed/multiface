// Auto-scroll runs inside the page the person is looking at, started from
// here; it reads like a person: smooth steps, sometimes a longer stop.
function mfScroll(speed, pauses) {
  if (window.__mfStop) window.__mfStop();
  let stopped = false;
  let timer = 0;
  let steps = 0;
  const onKey = (e) => {
    if (e.key === "Escape") stop();
  };
  function stop() {
    stopped = true;
    clearTimeout(timer);
    window.removeEventListener("keydown", onKey, true);
    window.__mfStop = null;
  }
  window.__mfStop = stop;
  window.addEventListener("keydown", onKey, true);
  const r = (a, b) => a + Math.random() * (b - a);
  const span = [null, [900, 2200], [500, 1400], [250, 800]][speed] || [
    500, 1400,
  ];
  function step() {
    if (stopped) return;
    steps++;
    const down = Math.random() < 0.9;
    window.scrollBy({
      top: (down ? 1 : -0.35) * r(180, 520 + speed * 120),
      behavior: "smooth",
    });
    let wait = r(span[0], span[1]);
    if (pauses && steps % Math.round(r(6, 14)) === 0) wait += r(2000, 9000);
    timer = setTimeout(step, wait);
  }
  step();
}
function mfStop() {
  if (window.__mfStop) window.__mfStop();
}

async function tab() {
  const [t] = await chrome.tabs.query({ active: true, currentWindow: true });
  return t;
}

document.getElementById("start").onclick = async () => {
  const t = await tab();
  const speed = Number(document.getElementById("speed").value);
  const pauses = document.getElementById("pauses").checked;
  await chrome.scripting.executeScript({
    target: { tabId: t.id },
    func: mfScroll,
    args: [speed, pauses],
  });
  window.close();
};
document.getElementById("stop").onclick = async () => {
  const t = await tab();
  await chrome.scripting.executeScript({
    target: { tabId: t.id },
    func: mfStop,
  });
  window.close();
};
document.getElementById("yt").onclick = () =>
  chrome.tabs.create({ url: "https://www.youtube.com/upload" });
document.getElementById("fb").onclick = () =>
  chrome.tabs.create({
    url: "https://business.facebook.com/latest/reels_composer",
  });

chrome.runtime.sendMessage({ t: "queue" }, (r) => {
  const el = document.getElementById("q");
  if (chrome.runtime.lastError || !r || !r.ok) {
    el.textContent = "MultiFace app not reachable";
    return;
  }
  const q = r.v.view.queue;
  const ready = q.filter(
    (x) => x.stage === "ready" && !x.uploaded.includes("youtube"),
  ).length;
  el.textContent = ready
    ? `${ready} video${ready === 1 ? "" : "s"} ready for YouTube`
    : "Open your office's Instagram or TikTok and press ▶ YouTube on a video";
});
