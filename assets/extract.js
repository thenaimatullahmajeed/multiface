// Runs in the post's own page, which the person's own sign-in opened, and
// reads that one post. Called again and again until it has an answer.
// The app fills in $SITE, $SIGNED (signed in or not) and $READY (page loaded).
(() => {
  const W = (window.__mfs = window.__mfs || { at: Date.now() });
  const TT = "$SITE" === "tiktok";
  const say = (v) => JSON.stringify(v);
  if (W.answer) return say(W.answer);
  const path = location.pathname;

  if (/^\/(accounts\/)?login/.test(path)) return say({ s: "login" });
  if (/^\/(challenge|accounts\/suspended|auth_platform)/.test(path))
    return say({ s: "check" });
  const seen = (q) =>
    [...document.querySelectorAll(q)].some((e) => e.offsetHeight > 40);
  if (TT && seen("#captcha_container, .captcha_verify_container, .captcha-verify-container"))
    return say({ s: "check" });

  const code = (path.match(
    TT ? /\/(?:video|photo)\/(\d{8,})/ : /\/(?:reel|reels|p|tv)\/([\w-]{5,})/,
  ) || [])[1];
  if (!code) return say({ s: $READY && Date.now() - W.at > 9000 ? "gone" : "wait" });

  const isPost = (x) =>
    TT
      ? String(x.id) === code && x.author && (x.video || x.imagePost)
      : x.code === code &&
        (x.video_versions || x.carousel_media || x.image_versions2);
  const search = (text) => {
    try {
      const stack = [JSON.parse(text)];
      while (stack.length) {
        const x = stack.pop();
        if (!x || typeof x !== "object") continue;
        if (isPost(x)) return x;
        for (const k in x) stack.push(x[k]);
      }
    } catch (_) {}
    return null;
  };
  const inPage = (doc) => {
    for (const s of doc.querySelectorAll(
      'script[type="application/json"], script#__UNIVERSAL_DATA_FOR_REHYDRATION__',
    )) {
      if (!s.textContent.includes(code)) continue;
      const x = search(s.textContent);
      if (x) return x;
    }
    return null;
  };

  const area = (v) => (v.width || 0) * (v.height || 0);
  const largest = (list) => [...(list || [])].sort((a, b) => area(b) - area(a))[0];
  // Instagram keeps its sharpest copies with picture and sound apart, mostly in
  // the newer formats (VP9, AV1), and its ready-made file is often only 720p.
  // The app puts picture and sound together without changing either.
  // The newer formats show the same detail with fewer bits.
  const worth = (r) => r.rate * (/av01/i.test(r.kind) ? 1.8 : /avc/i.test(r.kind) ? 1 : 1.5);
  function sharper(c, ready) {
    try {
      const doc = new DOMParser().parseFromString(c.video_dash_manifest, "text/xml");
      const all = [...doc.getElementsByTagName("Representation")].map((r) => {
        const of = (k) => r.getAttribute(k) || r.parentNode.getAttribute(k) || "";
        return {
          url: r.getElementsByTagName("BaseURL")[0]?.textContent.trim(),
          kind: of("mimeType") + " " + of("codecs"),
          width: +of("width"),
          height: +of("height"),
          rate: +of("bandwidth"),
        };
      });
      const best = (kind, size) =>
        all
          .filter((r) => r.url && kind.test(r.kind))
          .sort((a, b) => size(b) - size(a) || worth(b) - worth(a))[0];
      const video = best(/^video\/mp4.*(avc1|avc3|hvc1|hev1|vp09|vp9|av01)/i, area);
      const audio = best(/^audio.*mp4a/i, () => 0);
      const better =
        video &&
        (area(video) > area(ready) ||
          (area(video) === area(ready) && ready.bandwidth && worth(video) > ready.bandwidth));
      if (better && (audio || c.has_audio === false))
        return { url: video.url, audio: audio?.url || "", ready: ready.url, video: true, area: area(video) };
    } catch (_) {}
    return null;
  }
  function instagram(m) {
    const media = [];
    for (const c of m.carousel_media?.length ? m.carousel_media : [m]) {
      const video = largest(c.video_versions);
      const photo = largest(c.image_versions2?.candidates);
      if (video?.url)
        media.push({
          ...(sharper(c, video) || { url: video.url, video: true, area: area(video) }),
          // The size it was posted in, to say plainly when Instagram kept less.
          posted: [c.original_width || 0, c.original_height || 0],
        });
      else if (photo?.url) media.push({ url: photo.url, video: false });
    }
    return {
      user: (m.user || m.owner)?.username,
      caption: typeof m.caption === "string" ? m.caption : m.caption?.text,
      media,
    };
  }
  function tiktok(m) {
    let media = [];
    if (m.imagePost?.images?.length) {
      media = m.imagePost.images
        .map((i) => ({ url: i.imageURL?.urlList?.[0], video: false }))
        .filter((i) => i.url);
    } else {
      // The largest picture TikTok has, then the least squeezed copy of it.
      const size = (b) => (b.PlayAddr.Width || 0) * (b.PlayAddr.Height || 0);
      const best = (m.video.bitrateInfo || [])
        .filter((b) => b.PlayAddr?.UrlList?.[0] && !/bytevc2|h266/i.test(b.CodecType || ""))
        .sort((a, b) => size(b) - size(a) || (b.Bitrate || 0) - (a.Bitrate || 0))[0];
      const url = best?.PlayAddr.UrlList[0] || m.video.playAddr;
      if (url) media = [{ url, video: true }];
    }
    return { user: m.author.uniqueId || m.author, caption: m.desc, media };
  }
  const found = (x) => {
    const v = TT ? tiktok(x) : instagram(x);
    W.answer = {
      s: "item",
      code,
      user: String(v.user || "").toLowerCase(),
      caption: String(v.caption || ""),
      media: v.media,
    };
    return say(W.answer);
  };

  const here = inPage(document);
  // The page may leave the sharpest copies out; the site's own request has them.
  const whole = (m) =>
    TT || (m.carousel_media?.length ? m.carousel_media : [m]).every((c) => !c.video_versions || c.video_dash_manifest);
  if (here && (whole(here) || !$SIGNED || (W.asked && Date.now() - W.asked > 8000))) return found(here);
  if (here && !W.asked) {
    W.asked = Date.now();
    const sum = (m) => instagram(m).media.reduce((n, x) => n + (x.area || 0), 0);
    info()
      .then(({ x }) => found(x && sum(x) > sum(here) ? x : here))
      .catch(() => found(here));
  }
  if (here) return say({ s: "wait" });
  if (!$READY || Date.now() - W.at < 2500 || W.asked) return say({ s: "wait" });
  if (!TT && !$SIGNED) return say({ s: "login" });

  // Not in the page: the one request the site itself makes for a post.
  W.asked = Date.now();
  const refused = (status) => {
    W.answer = $SIGNED ? { s: "refused", status } : { s: "login" };
  };
  if (TT) {
    fetch(path, { credentials: "include" })
      .then(async (r) => {
        if (r.status === 404) return (W.answer = { s: "gone" });
        const x = inPage(new DOMParser().parseFromString(await r.text(), "text/html"));
        x ? found(x) : refused(r.status);
      })
      .catch(() => refused(0));
  } else {
    info()
      .then(({ r, x }) => {
        if (/\/accounts\/login/.test(r.url)) return (W.answer = { s: "login" });
        if (r.status === 404) return (W.answer = { s: "gone" });
        r.ok && x ? found(x) : refused(r.status);
      })
      .catch(() => refused(0));
  }
  return say({ s: "wait" });

  // The one request the site itself makes for a post.
  async function info() {
    const letters =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let id = 0n;
    for (const c of code.slice(0, 11)) id = id * 64n + BigInt(letters.indexOf(c));
    const r = await fetch(`/api/v1/media/${id}/info/`, {
      headers: {
        "x-ig-app-id": "936619743392459",
        "x-csrftoken": (document.cookie.match(/csrftoken=([^;]+)/) || [])[1] || "",
        "x-requested-with": "XMLHttpRequest",
      },
      credentials: "include",
    });
    const x = r.ok ? (await r.json().catch(() => null))?.items?.[0] : null;
    return { r, x };
  }
})();
