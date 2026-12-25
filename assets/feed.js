// Runs in the office's own profile page and notes which videos are there. It
// reads no more than the page shows and scrolls only as far as it is told.
// The app fills in $SITE, $USER, $SIGNED, $READY and $ROUNDS.
(() => {
  const TT = "$SITE" === "tiktok";
  const W = (window.__mff = window.__mff || { at: Date.now(), items: new Map(), rounds: 0, fresh: Date.now() });
  const say = (v) => JSON.stringify(v);
  const path = location.pathname;
  if (/^\/(accounts\/)?login/.test(path)) return say({ s: "login" });
  if (/^\/(challenge|accounts\/suspended|auth_platform)/.test(path)) return say({ s: "check" });
  const seen = (q) => [...document.querySelectorAll(q)].some((e) => e.offsetHeight > 40);
  if (TT && seen("#captcha_container, .captcha_verify_container, .captcha-verify-container")) return say({ s: "check" });

  // The page of the office asked for before may still stand here for some seconds.
  if (!path.toLowerCase().startsWith(TT ? "/@$USER" : "/$USER/")) return say({ s: $READY && Date.now() - W.at > 15000 ? "empty" : "wait" });

  const link = TT ? /^\/@([\w.]+)\/video\/(\d{8,})/ : /^\/(?:([\w.]+)\/)?reel\/([\w-]{5,})/;
  for (const a of document.querySelectorAll(TT ? 'a[href*="/video/"]' : 'a[href*="/reel/"]')) {
    let m = null;
    try {
      m = new URL(a.href, location.href).pathname.match(link);
    } catch (_) {}
    if (!m || (m[1] && m[1].toLowerCase() !== "$USER")) continue;
    const old = W.items.get(m[2]);
    const img = a.querySelector("img");
    const back = [...a.querySelectorAll("div")].map((d) => d.style.backgroundImage.match(/url\("?([^")]+)/)?.[1]).find(Boolean);
    const pic = img?.currentSrc || img?.src || back || "";
    if (!old) W.fresh = Date.now();
    if (!old || (!old.pic && pic)) W.items.set(m[2], { code: m[2], pic: /^https?:/.test(pic) ? pic : "" });
  }
  const now = Date.now();
  const calm = now - W.fresh;
  const all = () => [...W.items.values()];
  if (W.items.size) {
    if (calm < 1500) return say({ s: "wait" });
    if (W.rounds < $ROUNDS && calm < 6000) {
      if (now - (W.moved || 0) > 1800) {
        W.moved = now;
        W.rounds++;
        window.scrollTo(0, document.documentElement.scrollHeight);
      }
      return say({ s: "wait" });
    }
    return say({ s: "feed", items: all(), end: $ROUNDS > 0 && calm >= 6000 });
  }
  if (!$READY || now - W.at < 12000) return say({ s: "wait" });
  if (!TT && !$SIGNED) return say({ s: "login" });
  return say({ s: "empty" });
})();
