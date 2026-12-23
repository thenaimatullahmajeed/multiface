// On instagram.com and tiktok.com: buttons that send a video of the office's
// own account to YouTube, Facebook or both. A click sends that one video,
// nothing else is read: the page the person has open already holds the video,
// or one request asks for it, the same one the site makes when the video is
// opened.
(() => {
  if (window.__mfSource) return;
  window.__mfSource = true;

  const ask = (m) =>
    new Promise((res, rej) =>
      chrome.runtime.sendMessage(m, (r) => {
        if (chrome.runtime.lastError)
          return rej(
            new Error("MultiFace was updated. Reload this page (F5)."),
          );
        if (!r?.ok) return rej(new Error(r?.error || "No answer"));
        res(r.v);
      }),
    );
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const TT = location.hostname.endsWith("tiktok.com");
  const NAME = TT ? "TikTok" : "Instagram";
  const CODE = TT ? /\/video\/(\d{8,})/ : /\/(?:reel|reels|p|tv)\/([\w-]{5,})/;
  const LINKS = TT
    ? 'a[href*="/video/"]'
    : 'main a[href*="/reel/"], main a[href*="/p/"]';
  const NOT_USERS = new Set(
    "accounts explore direct reels stories p reel tv about legal api web challenge your_activity".split(
      " ",
    ),
  );

  const TEXT = {
    MULTIFACE_REPOST_NO_VIDEO: "This post has no video.",
  };
  function words(e) {
    const s = String(e?.message || e);
    try {
      const c = JSON.parse(s).code;
      return TEXT[c] || c;
    } catch (_) {
      return s;
    }
  }

  // ------------------------------------------------------------- UI
  const host = document.createElement("div");
  host.style.cssText =
    "position:fixed;inset:0;pointer-events:none;z-index:2147483000;";
  const root = host.attachShadow({ mode: "closed" });
  root.innerHTML = `
  <style>
    *{box-sizing:border-box;font-family:system-ui,Segoe UI,Roboto,sans-serif}
    .b{position:absolute;pointer-events:auto;display:flex;flex-direction:column;gap:6px;align-items:stretch}
    .b.sign button:not(.done):not(.work):not(.bad){display:none!important}
    button{border:0;cursor:pointer;font-weight:700;font-size:12px;line-height:1;border-radius:9px;padding:8px 10px;color:#fff;background:linear-gradient(135deg,#5B5CF6,#9B3CF2);box-shadow:0 3px 12px rgba(0,0,0,.45);display:flex;align-items:center;gap:6px;transition:transform .12s,filter .12s}
    button:hover{transform:translateY(-1px);filter:brightness(1.12)}
    button:disabled{cursor:default;filter:saturate(.6)}
    button.fb{background:#1b2440}
    button.done{background:#12805a}
    button.work{background:#7a5a10}
    button.bad{background:#a32b3a}
    .big{position:fixed;right:22px;bottom:22px;pointer-events:auto;display:flex;gap:8px}
    .big button{font-size:14px;padding:13px 18px;border-radius:14px}
    .card{position:fixed;right:22px;bottom:84px;width:340px;pointer-events:auto;background:#11131a;color:#eef;border:1px solid #2a2e3a;border-radius:16px;box-shadow:0 14px 50px rgba(0,0,0,.55);padding:16px;font-size:13.5px;line-height:1.45}
    .card b{display:block;font-size:15px;margin-bottom:6px}
    .row{display:flex;gap:8px;margin-top:12px}
    .gh{background:#232838;box-shadow:none}
    .bar{height:6px;background:#232838;border-radius:4px;overflow:hidden;margin-top:8px}
    .bar i{display:block;height:100%;background:linear-gradient(90deg,#5B5CF6,#9B3CF2);transition:width .4s}
  </style>
  <div id="tiles"></div><div id="open" class="big"></div><div id="card"></div>`;
  const $ = (id) => root.getElementById(id);

  // ---------------------------------------------------------- state
  let view = null; // the app's list for this profile
  let sending = null; // the code being asked for
  const byCode = new Map();

  async function refresh() {
    try {
      const r = await ask({ t: "queue" });
      view = r.view;
      byCode.clear();
      for (const q of view.queue) if (q.code) byCode.set(q.code, q);
    } catch (_) {
      view = null;
    }
  }

  // The account whose page is open, or null.
  function pageUser() {
    if (TT)
      return (
        (location.pathname.match(/^\/@([\w.]+)\/?$/) || [])[1]?.toLowerCase() ||
        null
      );
    const m = location.pathname.match(
      /^\/([\w.]+)(?:\/(?:reels|tagged)?\/?)?$/,
    );
    return m && !NOT_USERS.has(m[1]) ? m[1].toLowerCase() : null;
  }
  const openCode = () => (location.pathname.match(CODE) || [])[1] || null;

  const WORKING = ["waiting", "downloading", "cleaning"];

  // The first button also tells how the video is doing.
  function label(code) {
    const q = byCode.get(code);
    if (sending === code) return ["Sending…", "work"];
    if (!q) return ["▶ YouTube", ""];
    if (q.stage === "downloading")
      return [`${Math.round(q.progress * 100)}%`, "work"];
    if (q.stage === "waiting") return ["Starting…", "work"];
    if (q.stage === "cleaning") return ["Cleaning…", "work"];
    if (q.stage === "failed") return ["↻ YouTube", "bad"];
    if (q.published.includes("youtube")) return ["✓ On YouTube", "done"];
    if (q.uploaded.includes("youtube")) return ["✓ YouTube", "done"];
    return ["▶ YouTube", ""];
  }

  function makeButtons(code, user) {
    const box = document.createElement("div");
    const add = (dest, text, tip) => {
      const x = document.createElement("button");
      x.textContent = text;
      x.title = tip;
      x.onclick = (e) => {
        e.preventDefault();
        e.stopPropagation();
        send(code, user(), dest);
      };
      box.append(x);
    };
    add("youtube", "▶ YouTube", "Send to YouTube");
    add("facebook", "f Facebook", "Send to Facebook");
    add("both", "Both", "Send to YouTube and Facebook");
    paintButtons(box, code);
    return box;
  }
  function paintButtons(box, code) {
    const [text, cls] = label(code);
    const [yt, fb, both] = box.children;
    const q = byCode.get(code);
    if (yt.textContent !== text) yt.textContent = text;
    yt.className = cls;
    const busy = Boolean(sending);
    for (const x of box.children) x.disabled = busy;
    const on = view?.settings.facebook ? "" : "none";
    fb.style.display = on;
    both.style.display = on && "none";
    const sent = q?.uploaded.includes("facebook");
    const face = sent ? "✓ Facebook" : "f Facebook";
    fb.className = sent ? "fb done" : "fb";
    if (fb.textContent !== face) fb.textContent = face;
    both.className = "fb";
    if (q?.uploaded.length) both.style.display = "none";
  }

  // The choice opens on the video under the mouse; a video already sent keeps
  // a small sign of how it is doing. All of it floats above the page instead
  // of inside it: the site redraws its grid all the time and would drop it.
  const mouse = { x: -1, y: -1 };
  const tiles = new Map();
  function layout() {
    const user = pageUser();
    const seen = new Set();
    if (view && user && !openCode()) {
      for (const a of document.querySelectorAll(LINKS)) {
        const href = a.getAttribute("href");
        const code = (href.match(CODE) || [])[1];
        if (!code || seen.has(code)) continue;
        if (TT && !href.toLowerCase().includes(`/@${user}/`)) continue;
        const known = byCode.has(code) || sending === code;
        const r = a.getBoundingClientRect();
        const over =
          mouse.x >= r.left &&
          mouse.x < r.right &&
          mouse.y >= r.top &&
          mouse.y < r.bottom;
        if (!over && !known) continue;
        if (r.width < 90 || r.bottom < 0 || r.top > innerHeight) continue;
        // Photos have no video to send.
        if (!TT && !/\/reel\//.test(href) && !a.querySelector("svg, video"))
          continue;
        seen.add(code);
        let t = tiles.get(code);
        if (!t) {
          t = makeButtons(code, () => pageUser());
          t.classList.add("b");
          $("tiles").append(t);
          tiles.set(code, t);
        }
        t.style.transform = `translate(${Math.round(r.left + 8)}px,${Math.round(r.top + 8)}px)`;
        paintButtons(t, code);
        t.classList.toggle("sign", !over);
      }
    }
    for (const [code, t] of tiles) {
      if (!seen.has(code)) {
        t.remove();
        tiles.delete(code);
      }
    }
  }

  let shownOpen = null;
  function paintOpen() {
    const code = view ? openCode() : null;
    const bar = $("open");
    if (code !== shownOpen) {
      shownOpen = code;
      bar.replaceChildren();
      if (code) {
        const box = makeButtons(code, () => null);
        box.style.cssText = "display:flex;gap:8px";
        bar.append(box);
      }
    } else if (code && bar.firstChild) {
      paintButtons(bar.firstChild, code);
    }
  }

  let cardFor = null;
  function card(title, text, buttons = [], progress = null) {
    const c = $("card");
    c.className = "card";
    c.replaceChildren();
    const b = document.createElement("b");
    b.textContent = title;
    const p = document.createElement("div");
    p.textContent = text;
    c.append(b, p);
    if (progress !== null) {
      const bar = document.createElement("div");
      bar.className = "bar";
      const i = document.createElement("i");
      i.style.width = `${Math.max(4, Math.round(progress * 100))}%`;
      bar.append(i);
      c.append(bar);
    }
    if (buttons.length) {
      const row = document.createElement("div");
      row.className = "row";
      for (const [name, cls, fn] of buttons) {
        const x = document.createElement("button");
        x.textContent = name;
        x.className = cls;
        x.onclick = fn;
        row.append(x);
      }
      c.append(row);
    }
  }
  function closeCard() {
    cardFor = null;
    $("card").className = "";
    $("card").replaceChildren();
  }

  // --------------------------------------------- the one video's details

  // The page the person opened holds the video's data already.
  function search(text, wanted) {
    try {
      const stack = [JSON.parse(text)];
      while (stack.length) {
        const x = stack.pop();
        if (!x || typeof x !== "object") continue;
        if (wanted(x)) return x;
        for (const k in x) stack.push(x[k]);
      }
    } catch (_) {}
    return null;
  }
  const isPost = (code) => (x) =>
    TT
      ? String(x.id) === code && x.video && x.author
      : x.code === code && (x.video_versions || x.carousel_media);
  function fromPage(doc, code) {
    const found = [
      ...doc.querySelectorAll(
        TT
          ? "script#__UNIVERSAL_DATA_FOR_REHYDRATION__"
          : 'script[type="application/json"]',
      ),
    ];
    for (const s of found) {
      const t = s.textContent;
      if (!t.includes(code)) continue;
      const x = search(t, isPost(code));
      if (x) return x;
    }
    return null;
  }

  const ALPHABET =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
  function mediaId(code) {
    let n = 0n;
    for (const c of code.slice(0, 11))
      n = n * 64n + BigInt(ALPHABET.indexOf(c));
    return n.toString();
  }

  // After the site says no, leave it alone for a while.
  const PAUSE = 10 * 60 * 1000;
  function paused() {
    const until = Number(sessionStorage.getItem("mf_pause") || 0);
    return Math.max(0, until - Date.now());
  }
  function refused(status) {
    sessionStorage.setItem("mf_pause", String(Date.now() + PAUSE));
    return new Error(
      `${NAME} did not give this video (${status}). Wait 10 minutes, then try again.`,
    );
  }

  async function details(code, user) {
    const here = fromPage(document, code);
    if (here) return here;
    if (paused())
      throw new Error(
        `${NAME} asked to slow down. Try again in ${Math.ceil(paused() / 60000)} min.`,
      );
    return TT ? askTikTok(code, user) : askInstagram(code);
  }

  async function askInstagram(code) {
    const csrf = (document.cookie.match(/csrftoken=([^;]+)/) || [])[1] || "";
    const r = await fetch(`/api/v1/media/${mediaId(code)}/info/`, {
      headers: {
        "x-ig-app-id": "936619743392459",
        "x-csrftoken": csrf,
        "x-requested-with": "XMLHttpRequest",
      },
      credentials: "include",
    });
    if (/\/accounts\/login/.test(r.url))
      throw new Error("Sign in to Instagram in this profile first.");
    let v = null;
    try {
      v = await r.json();
    } catch (_) {}
    const it = v?.items?.[0];
    if (r.ok && it) return it;
    if (r.status === 404) throw new Error("Instagram did not find this video.");
    throw refused(r.status);
  }

  // The video's own page, as a click on it opens.
  async function askTikTok(code, user) {
    const name =
      user || (location.pathname.match(/^\/@([\w.]+)/) || [])[1] || "";
    const r = await fetch(`/@${name}/video/${code}`, {
      credentials: "include",
    });
    if (r.status === 404) throw new Error("TikTok did not find this video.");
    const doc = new DOMParser().parseFromString(await r.text(), "text/html");
    const it = r.ok && fromPage(doc, code);
    if (it) return it;
    throw refused(r.status);
  }

  function toItem(m, code) {
    return TT ? tiktokItem(m, code) : instagramItem(m, code);
  }
  function tiktokItem(m, code) {
    // The sharpest copy every player and YouTube can read.
    const best = (m.video.bitrateInfo || [])
      .filter(
        (b) => /h264/i.test(b.CodecType || "") && b.PlayAddr?.UrlList?.[0],
      )
      .sort((a, b) => (b.Bitrate || 0) - (a.Bitrate || 0))[0];
    const url = best?.PlayAddr.UrlList[0] || m.video.playAddr;
    if (!url) throw new Error(TEXT.MULTIFACE_REPOST_NO_VIDEO);
    return {
      id: `tt_${code}`,
      source: "tiktok",
      code,
      user: String(m.author.uniqueId || m.author || "").toLowerCase(),
      caption: m.desc || "",
      duration_s: m.video.duration || 0,
      video_url: url,
      thumb: m.video.cover || "",
    };
  }
  function instagramItem(m, code) {
    const v =
      m.video_versions?.length || !m.carousel_media
        ? m
        : m.carousel_media.find((c) => c.video_versions?.length);
    // The largest picture size Instagram offers.
    const best = [...(v?.video_versions || [])].sort(
      (a, b) =>
        (b.width || 0) * (b.height || 0) - (a.width || 0) * (a.height || 0),
    )[0];
    if (!best?.url) throw new Error(TEXT.MULTIFACE_REPOST_NO_VIDEO);
    const pics = v.image_versions2?.candidates || [];
    return {
      id: `ig_${String(m.pk || m.id || mediaId(code)).split("_")[0]}`,
      source: "instagram",
      code,
      user: String((m.user || m.owner)?.username || "").toLowerCase(),
      caption:
        (typeof m.caption === "string" ? m.caption : m.caption?.text) || "",
      duration_s: v.video_duration || 0,
      video_url: best.url,
      thumb: pics[pics.length > 3 ? 3 : 0]?.url || "",
    };
  }

  // The clicked TikTok video, read by TikTok's own page when its file server
  // answers nobody else. The worker takes it in parts.
  const PART = 3 * 1024 * 1024;
  let held = null;
  async function onWorker(m) {
    if (m.t === "page-video") {
      const r = await fetch(m.url, { credentials: "include" });
      if (!r.ok) throw new Error(`http ${r.status}`);
      held = new Uint8Array(await r.arrayBuffer());
      return { size: held.length };
    }
    if (m.t === "page-part") {
      const part = held.subarray(m.at, m.at + PART);
      let s = "";
      for (let i = 0; i < part.length; i += 0x8000)
        s += String.fromCharCode.apply(null, part.subarray(i, i + 0x8000));
      return btoa(s);
    }
    held = null;
    return null;
  }
  if (TT)
    chrome.runtime.onMessage.addListener((m, _from, reply) => {
      onWorker(m).then(
        (v) => reply({ ok: true, v }),
        (e) => reply({ ok: false, error: String(e?.message || e) }),
      );
      return true;
    });

  // -------------------------------------------------------------- send
  async function send(code, expectUser, dest) {
    if (sending) return;
    const q = byCode.get(code);
    // Already here or on its way: only the upload page is needed.
    if (
      q &&
      (WORKING.includes(q.stage) || (q.stage === "ready" && q.checker_ok))
    ) {
      const go = () => {
        closeCard();
        ask({ t: "open-upload", dest, id: q.id }).catch((e) =>
          card("Not opened", words(e), [["OK", "gh", closeCard]]),
        );
      };
      if (!q.uploaded.includes(dest)) return go();
      return card(
        "Already sent",
        `This video went to ${dest === "facebook" ? "Facebook" : "YouTube"} before. Send it once more?`,
        [
          ["Send again", "", go],
          ["No", "gh", closeCard],
        ],
      );
    }
    sending = code;
    closeCard();
    paint();
    try {
      const item = toItem(await details(code, expectUser), code);
      if (!item.user) item.user = expectUser || "";
      await deliver(item, dest);
    } catch (e) {
      card("Not sent", words(e), [["OK", "gh", closeCard]]);
    } finally {
      sending = null;
      await refresh();
      paint();
    }
  }

  async function deliver(item, dest) {
    const r = await ask({ t: "send", item, dest });
    if (r.ok) {
      cardFor = item.code;
      return;
    }
    if (String(r.error).includes("ACCOUNT_NEW")) {
      card(
        `Is @${item.user} on ${NAME} your office's own account?`,
        "MultiFace sends videos only from accounts you confirm. Say yes only if your office owns these videos or may publish them. It asks once per account.",
        [
          [
            "Yes, it is ours",
            "",
            async () => {
              closeCard();
              try {
                await ask({
                  t: "account-add",
                  user: TT ? `tiktok:${item.user}` : item.user,
                });
                await deliver(item, dest);
              } catch (e) {
                card("Not sent", words(e), [["OK", "gh", closeCard]]);
              }
            },
          ],
          ["No", "gh", closeCard],
        ],
      );
      return;
    }
    throw new Error(r.error);
  }

  // Progress of the video sent last, here too.
  function paintCard() {
    if (!cardFor) return;
    const q = byCode.get(cardFor);
    if (!q) return;
    const title = q.title || "Video";
    if (q.stage === "failed") {
      card("Not ready", words(q.error || "It failed."), [
        [
          "Try again",
          "",
          async () => {
            const r = await ask({ t: "retry", id: q.id }).catch((e) => ({
              error: words(e),
            }));
            if (r.error)
              card("Not sent", words(r.error), [["OK", "gh", closeCard]]);
          },
        ],
        ["Close", "gh", closeCard],
      ]);
    } else if (q.stage === "ready") {
      card("✓ Ready", title, [["OK", "gh", closeCard]], 1);
      cardFor = null;
      setTimeout(() => cardFor || closeCard(), 5000);
    } else {
      const f = q.stage === "cleaning" ? 0.9 : 0.05 + 0.8 * q.progress;
      card(
        q.stage === "cleaning" ? "Cleaning the video…" : "Downloading…",
        title,
        [],
        f,
      );
    }
  }

  function paint() {
    layout();
    paintOpen();
    paintCard();
  }

  // ------------------------------------------------------------- loop
  let queued = false;
  function soon() {
    if (queued) return;
    queued = true;
    requestAnimationFrame(() => {
      queued = false;
      layout();
    });
  }
  addEventListener(
    "mousemove",
    (e) => {
      mouse.x = e.clientX;
      mouse.y = e.clientY;
      soon();
    },
    { passive: true, capture: true },
  );
  document.documentElement.addEventListener("mouseleave", () => {
    mouse.x = -1;
    soon();
  });
  addEventListener("scroll", soon, { passive: true, capture: true });
  addEventListener("resize", soon);

  async function start() {
    document.documentElement.appendChild(host);
    if (!TT)
      ask({
        t: "login",
        site: "instagram",
        on: /ds_user_id=/.test(document.cookie),
      }).catch(() => {});
    let n = 0;
    for (;;) {
      if (document.visibilityState === "visible") {
        const working =
          sending || (view?.queue || []).some((q) => WORKING.includes(q.stage));
        if (working || n % 5 === 0) await refresh();
        paint();
        n++;
      }
      await sleep(700);
    }
  }
  start();
})();
