// Looks through the results of a search on YouTube for a video that is out already:
// the same words in the title and the same length. Nothing is pressed or opened here.
const bare = (s) => String(s || "").normalize("NFKC").toLowerCase().replace(/https?:\S+/g, " ").replace(/[#@][\p{L}\p{M}\p{N}_.]+/gu, " ").replace(/[^\p{L}\p{M}\p{N}]+/gu, " ").trim();
const pairs = (s) => { const t = s.replace(/ /g, ""), m = new Map(); for (let i = 0; i + 1 < t.length; i++) m.set(t.slice(i, i + 2), (m.get(t.slice(i, i + 2)) || 0) + 1); return m; };
/** How much two titles have in common, 0 to 1. A title that was only cut short is the same one. */
function common(x, y) {
  const a = bare(x), b = bare(y);
  if (!a || !b) return 0;
  if (a === b) return 1;
  const [s, l] = a.length < b.length ? [a, b] : [b, a];
  if (s.length >= 14 && l.startsWith(s)) return 0.95;
  const p = pairs(a), q = pairs(b);
  let n = 0, all = 0;
  for (const [k, v] of p) (n += Math.min(v, q.get(k) || 0)), (all += v);
  for (const v of q.values()) all += v;
  return all ? (2 * n) / all : 0;
}
const secs = (t) => { const m = String(t || "").match(/\d+(:\d\d){1,2}/); return m ? m[0].split(":").reduce((a, b) => a * 60 + +b, 0) : 0; };
const wordsOf = (x) => (x ? x.content || x.simpleText || (x.runs || []).map((r) => r.text).join("") : "");
/** Every video of the page's own data, however the site packs it this month. */
function results(data) {
  const out = new Map(), add = (id, title, time, who) => { if (/^[\w-]{11}$/.test(id || "") && title && !out.has(id)) out.set(id, { id, title, secs: secs(time), who: who || "" }); };
  const walk = (o) => {
    if (!o || typeof o !== "object") return;
    if (Array.isArray(o)) return o.forEach(walk);
    for (const [k, v] of Object.entries(o)) {
      if (/^(video|compactVideo|videoWithContext|gridVideo)Renderer$/.test(k) && v) add(v.videoId, wordsOf(v.title || v.headline), wordsOf(v.lengthText), wordsOf(v.ownerText || v.longBylineText || v.shortBylineText));
      else if (k === "reelItemRenderer" && v) add(v.videoId, wordsOf(v.headline), "", "");
      else if (k === "shortsLockupViewModel" && v) add(v.onTap?.innertubeCommand?.reelWatchEndpoint?.videoId || (String(v.entityId).match(/[\w-]{11}$/) || [])[0], wordsOf(v.overlayMetadata?.primaryText), "", "");
      else if (k === "lockupViewModel" && v && !/PLAYLIST|CHANNEL|ALBUM/.test(v.contentType || "")) add(v.contentId, wordsOf(v.metadata?.lockupMetadataViewModel?.title), (JSON.stringify(v.contentImage || {}).match(/"text":"(\d+(?::\d\d){1,2})"/) || [])[1], "");
      walk(v);
    }
  };
  walk(data);
  return [...out.values()];
}
/** The data that the page was drawn from. */
function given(doc) {
  for (const e of doc.scripts) {
    const t = e.textContent, i = t.indexOf("ytInitialData = ");
    if (i < 0) continue;
    try {
      return JSON.parse(t.slice(i + 16).replace(/;\s*(var .*|window.*)?$/s, ""));
    } catch {
      const to = t.lastIndexOf("}");
      try { return JSON.parse(t.slice(i + 16, to + 1)); } catch {}
    }
  }
  return null;
}
/** The same from what stands on the page, for the day the site packs its data in another way. Lengths come from the videos' own pages. */
function drawn(doc) {
  const out = new Map();
  for (const a of doc.querySelectorAll("h3 a[href], a#video-title[href]")) {
    const id = (a.getAttribute("href").match(/(?:[?&]v=|\/shorts\/)([\w-]{11})/) || [])[1], title = (a.getAttribute("title") || a.textContent || "").trim();
    if (id && title && !out.has(id)) out.set(id, { id, title, secs: 0, who: "" });
  }
  return [...out.values()];
}
/** 2 the same video, 1 most likely the same, 0 another one. */
function verdict(x, want) {
  if (!x.secs || Math.abs(x.secs - want.secs) > 1.2) return 0;
  const n = Math.max(...want.lines.map((l) => common(x.title, l)));
  // "Cute cat" fits many: a very short title only counts with the creator's own name on the channel.
  if (bare(x.title).length < 14) return n === 1 && want.names.some((w) => common(w, x.who) > 0.8) ? 1 : 0;
  return n >= 0.9 ? 2 : n >= 0.7 ? 1 : 0;
}

const NO_THANKS = /reject all|decline all|ablehnen|tout refuser|rechazar todo|rifiuta tutto|rejeitar tudo|alles afwijzen|avvisa alla|avvis alle|afvis alle|hylkää kaikki|odrzuć wszystko|tümünü reddet|رفض الكل|отклонить все|すべて拒否/i;
let asked = false;
visits.twin = async () => {
  if (asked) return;
  if (/^consent\./.test(location.hostname)) {
    const b = [...presses(document)].find((e) => NO_THANKS.test(said_(e)));
    if (b) (asked = true), b.click();
    else if (go("consent") > 20000) tell("failed", "YouTube asks about cookies first");
    return;
  }
  const data = given(document), read = data ? results(data) : [], all = read.length ? read : drawn(document);
  if (!all.length && !data || !data && go("data") < 5000) return go("data") > 15000 ? tell("failed", "The search on YouTube did not open") : undefined;
  asked = true;
  try {
    const near = all.map((x) => ({ ...x, near: Math.max(...job.lines.map((l) => common(x.title, l))) })).filter((x) => x.near >= 0.7).sort((a, b) => b.near - a.near).slice(0, 8);
    let best = null, blind = 0;
    for (const x of near) {
      if (!x.secs || !x.who) {
        // Shorts stand in the list without their length; the page of the video says it.
        try {
          const r = await fetch(`${location.origin}/watch?v=${x.id}`, { credentials: "include" }), t = r.ok ? await r.text() : "";
          x.secs = +(t.match(/"lengthSeconds":"(\d+)"/) || [])[1] || x.secs;
          x.who = x.who || JSON.parse(`"${(t.match(/"(?:ownerChannelName|author)":"((?:[^"\\]|\\.)*)"/) || [])[1] || ""}"`);
        } catch {}
        if (!x.secs) blind++;
        await new Promise((f) => setTimeout(f, 400 + Math.random() * 700));
      }
      const v = verdict(x, job);
      if (v > (best?.v || 0)) best = { ...x, v };
      if (v === 2) break;
    }
    if (!best && blind) return tell("failed", "YouTube did not show the length of a video with the same title");
    finish(best ? { link: `https://www.youtube.com/watch?v=${best.id}`, kind: best.v === 2 ? "matched" : "relevant", title: best.title, who: best.who, secs: best.secs, n: all.length } : { link: "", n: all.length });
  } catch (e) {
    tell("failed", "The search could not be read: " + e);
  }
};
const said_ = (e) => `${e.getAttribute("aria-label") || ""} ${words(e)}`;

listen(() => {}, () => {});
