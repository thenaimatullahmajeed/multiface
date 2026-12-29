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

  const GRID = "$GRID" === "true";
  const link = TT ? /^\/@([\w.]+)\/(?:video|photo)\/(\d{8,})/ : GRID ? /^\/(?:([\w.]+)\/)?p\/([\w-]{5,})/ : /^\/(?:([\w.]+)\/)?reel\/([\w-]{5,})/;
  for (const a of document.querySelectorAll(TT ? 'a[href*="/video/"], a[href*="/photo/"]' : GRID ? 'a[href*="/p/"]' : 'a[href*="/reel/"]')) {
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
    if (!old || (!old.pic && pic)) W.items.set(m[2], { code: m[2], pic: /^https?:/.test(pic) ? pic : "", photo: TT ? /\/photo\//.test(a.href) : GRID });
  }
  /** The profile's own name and picture, as its page shows them. */
  const who = () => {
    const h = document.querySelector("header"), t = (document.querySelector('meta[property="og:title"]')?.content || document.title || "").trim();
    const name = TT ? document.querySelector('[data-e2e="user-subtitle"], [data-e2e="user-title"]')?.textContent : (t.match(/^(.+?)\s*\(@/) || [])[1];
    const imgs = [...(h || document).querySelectorAll("img")].filter((i) => /^https?:/.test(i.currentSrc || i.src));
    const img = TT ? document.querySelector('[data-e2e="user-avatar"] img, [class*="ImgAvatar"]') : imgs.find((i) => (i.alt || "").toLowerCase().includes("$USER")) || (h && imgs.find((i) => i.offsetWidth > 60 && Math.abs(i.offsetWidth - i.offsetHeight) < 4));
    const own = document.querySelector('meta[property="og:image"]')?.content || "";
    return { name: W.person?.full_name || name || "", face: W.person?.profile_pic_url_hd || W.person?.profile_pic_url || img?.currentSrc || img?.src || (/static|rsrc/.test(own) ? "" : own) };
  };
  // Instagram's own request for a profile has the picture for sure; the page asks it itself too.
  if (!TT && !W.met && $SIGNED) {
    W.met = Date.now();
    fetch("/api/v1/users/web_profile_info/?username=$USER", { headers: { "x-ig-app-id": "936619743392459", "x-requested-with": "XMLHttpRequest" }, credentials: "include" })
      .then((r) => (r.ok ? r.json() : null)).then((v) => (W.person = v?.data?.user || null)).catch(() => {}).finally(() => (W.known = true));
  }
  if (!TT && W.met && !W.known && Date.now() - W.met < 6000 && !who().face) return say({ s: "wait" });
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
    return say({ s: "feed", items: all(), ...who(), end: $ROUNDS > 0 && calm >= 6000 });
  }
  if (!$READY || now - W.at < 12000) return say({ s: "wait" });
  if (!TT && !$SIGNED) return say({ s: "login" });
  return say({ s: "empty", ...who() });
})();
