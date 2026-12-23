// MultiFace panel inside YouTube Studio and Facebook's reel composer. The
// video the person clicked on Instagram or TikTok goes into the upload box of the tab
// that click opened, with its title and description. Everything else on the
// page (audience, visibility, Publish) stays with the person.
(() => {
  if (window.__mfRepost) return;
  window.__mfRepost = true;

  const isYT = location.hostname === "studio.youtube.com";
  const DEST = isYT ? "youtube" : "facebook";
  const CHUNK = 4 * 1024 * 1024;

  const ask = (m) =>
    new Promise((res, rej) =>
      chrome.runtime.sendMessage(m, (r) => {
        if (chrome.runtime.lastError)
          return rej(new Error(chrome.runtime.lastError.message));
        if (!r?.ok)
          return rej(new Error(r?.error || "No answer from MultiFace"));
        res(r.v);
      }),
    );
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  function fbComposer() {
    return /reels_composer|\/composer|reels\/create/.test(location.href);
  }
  function panelPage() {
    return isYT || fbComposer();
  }

  // ---------------------------------------------------------------- UI
  const host = document.createElement("div");
  host.style.cssText = "position:fixed;top:72px;right:12px;z-index:2147483646;";
  const root = host.attachShadow({ mode: "closed" });
  root.innerHTML = `
  <style>
    *{box-sizing:border-box;font-family:system-ui,Segoe UI,Roboto,sans-serif}
    .box{width:330px;max-height:calc(100vh - 100px);overflow:auto;background:#11131a;color:#eef;border:1px solid #2a2e3a;border-radius:14px;box-shadow:0 10px 40px rgba(0,0,0,.45);font-size:13px}
    .hd{display:flex;align-items:center;gap:8px;padding:10px 12px;border-bottom:1px solid #222634;position:sticky;top:0;background:#11131a}
    .hd b{flex:1}
    .logo{width:22px;height:22px;display:grid;place-items:center}
    button{border:0;border-radius:8px;padding:6px 10px;cursor:pointer;font-weight:600;font-size:12px}
    .pri{background:linear-gradient(135deg,#5B5CF6,#9B3CF2);color:#fff}.pri:disabled{opacity:.45;cursor:default}
    .gh{background:#232838;color:#dde}
    .it{display:flex;gap:10px;padding:10px 12px;border-bottom:1px solid #1d2130}
    .th{width:54px;height:86px;border-radius:8px;background:#232838;object-fit:cover;flex:none}
    .t{font-weight:600;line-height:1.3;margin-bottom:4px;word-break:break-word}
    .m{color:#99a;font-size:11px;margin-bottom:6px}
    .row{display:flex;gap:6px;flex-wrap:wrap}
    .ok{color:#3ddc97}.wait{color:#f5a524}.bad{color:#ff6b7a}
    .bar{height:5px;background:#232838;border-radius:4px;overflow:hidden;margin:4px 0}
    .bar i{display:block;height:100%;background:linear-gradient(135deg,#5B5CF6,#9B3CF2)}
    .pill{position:fixed;top:72px;right:12px;background:linear-gradient(135deg,#5B5CF6,#9B3CF2);color:#fff;border-radius:20px;padding:8px 12px;font-weight:700;cursor:pointer;box-shadow:0 6px 20px rgba(0,0,0,.4)}
    .msg{padding:10px 12px;color:#bbc}
    .cur{padding:12px;border-bottom:1px solid #1d2130}
    .opt{display:block;width:100%;text-align:left;background:#1a1e2b;color:#dde;border:1px solid #2a2e3a;font-weight:500;line-height:1.35;margin-top:6px;padding:8px 10px}
    .opt.on{border-color:#8b6bff;background:#231d3d;color:#fff}
    .h{color:#99a;font-size:11px;text-transform:uppercase;letter-spacing:.04em;margin-top:10px}
    summary{cursor:pointer;padding:10px 12px;color:#99a}
  </style>
  <div class="pill" id="pill" style="display:none">MultiFace ▸</div>
  <div class="box" id="box">
    <div class="hd"><div class="logo"><svg viewBox="48 48 928 928" width="22" height="22"><title>MultiFace</title><defs><linearGradient id="mfg" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#5B5CF6"/><stop offset="1" stop-color="#9B3CF2"/></linearGradient></defs><rect x="48" y="48" width="928" height="928" rx="220" fill="url(#mfg)"/><circle cx="392" cy="392" r="228" fill="#fff" fill-opacity=".2"/><circle cx="482" cy="482" r="228" fill="#fff" fill-opacity=".38"/><circle cx="578" cy="578" r="236" fill="#fff"/><rect x="494" y="494" width="46" height="96" rx="23" fill="#6D4AF0"/><rect x="616" y="494" width="46" height="96" rx="23" fill="#6D4AF0"/><path d="M486 664 Q578 742 670 664" fill="none" stroke="#6D4AF0" stroke-width="40" stroke-linecap="round"/></svg></div><b id="name">MultiFace</b>
      <button class="gh" id="min" title="Hide">–</button></div>
    <div id="list"><div class="msg">Loading…</div></div>
  </div>`;
  const $ = (id) => root.getElementById(id);
  let collapsed = sessionStorage.getItem("mf_collapsed") === "1";
  function applyCollapsed() {
    $("box").style.display = collapsed ? "none" : "";
    $("pill").style.display = collapsed ? "" : "none";
  }
  $("min").onclick = () => {
    collapsed = true;
    sessionStorage.setItem("mf_collapsed", "1");
    applyCollapsed();
  };
  $("pill").onclick = () => {
    collapsed = false;
    sessionStorage.setItem("mf_collapsed", "0");
    applyCollapsed();
  };

  let view = null;
  let busy = null;
  // The video this tab was opened for, and the one now in the upload box.
  let mine = null;
  let inBox = null;
  let videoLink = "";
  const thumbs = {};
  const SITE = isYT ? "YouTube" : "Facebook";

  const ERRORS = {
    MULTIFACE_REPOST_DOWNLOAD_FAILED:
      "The download did not finish. Check the internet, then try again.",
    MULTIFACE_REPOST_INTERRUPTED: "It was cut off. Try again.",
    MULTIFACE_REPOST_FFMPEG_CHECKSUM:
      "The video tool is missing. Install MultiFace again.",
  };
  function errorText(e) {
    try {
      const c = JSON.parse(e).code;
      return ERRORS[c] || c;
    } catch (_) {
      return String(e);
    }
  }
  function esc(s) {
    return String(s).replace(
      /[&<>"]/g,
      (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c],
    );
  }

  const find = (id) => view?.view.queue.find((q) => q.id === id) || null;
  const isReady = (q) => q.stage === "ready" && q.checker_ok;

  function status(q) {
    if (q.published.includes(DEST))
      return `<span class="ok">✓ Published on ${SITE}</span>`;
    if (isReady(q)) return `<span class="ok">✓ Ready · metadata removed</span>`;
    if (q.stage === "failed")
      return `<span class="bad">${esc(errorText(q.error || "Failed"))}</span>`;
    const f = q.stage === "cleaning" ? 0.9 : 0.05 + 0.8 * (q.progress || 0);
    const t =
      q.stage === "cleaning"
        ? "Cleaning and checking…"
        : `Downloading ${Math.round((q.progress || 0) * 100)}%`;
    return `<span class="wait">${t}</span><div class="bar"><i style="width:${Math.round(f * 100)}%"></i></div>`;
  }

  function thumb(q) {
    return `<img class="th" data-th="${esc(q.id)}" ${thumbs[q.id] ? `src="${thumbs[q.id]}"` : ""}>`;
  }

  // The video of this tab, large: its state, title choices, what is next.
  function current(q) {
    const titles = isYT
      ? q.titles
      : [...new Set([q.facebook_title, ...q.titles].filter(Boolean))];
    const now = title(q);
    const where = inBox === q.id;
    return `<div class="cur" data-id="${esc(q.id)}">
      <div style="display:flex;gap:10px">${thumb(q)}
        <div style="min-width:0;flex:1">
          <div class="m">from @${esc(q.user)}</div>
          <div class="t">${esc(now)}</div>
          <div class="m">${busy === q.id ? '<span class="wait">Putting it into the upload box…</span>' : where && !q.published.includes(DEST) ? `<span class="ok">✓ In the upload box.</span> Check the settings, then press Publish.` : status(q)}</div>
        </div></div>
      ${
        titles.length > 1
          ? `<div class="h">Title${q.ai_text ? " (Groq)" : ""}</div>${titles
              .slice(0, 4)
              .map(
                (t, i) =>
                  `<button class="opt ${t === now ? "on" : ""}" data-title="${i}">${esc(t)}</button>`,
              )
              .join("")}`
          : view.view.has_groq_key
            ? ""
            : `<div class="m" style="margin-top:8px">Add a Groq key in MultiFace for better titles and hashtags.</div>`
      }
      <div class="row" style="margin-top:10px">
        ${q.stage === "failed" ? `<button class="pri" data-a="retry">Try again</button>` : ""}
        ${isReady(q) && !where ? `<button class="pri" data-a="ins" ${busy ? "disabled" : ""}>Insert</button>` : ""}
        ${view.view.has_groq_key && isReady(q) ? `<button class="gh" data-a="rewrite">New titles</button>` : ""}
        <button class="gh" data-a="cd">Copy description</button>
        ${where && !q.published.includes(DEST) ? `<button class="gh" data-a="pub">Mark published</button>` : ""}
      </div></div>`;
  }

  function row(q) {
    const sent = q.uploaded.includes(DEST);
    return `<div class="it" data-id="${esc(q.id)}">${thumb(q)}
      <div style="min-width:0;flex:1">
        <div class="t">${esc(title(q))}</div>
        <div class="m">${status(q)}${sent && !q.published.includes(DEST) ? ` · sent` : ""}</div>
        <div class="row">
          ${isReady(q) ? `<button class="pri" data-a="ins" ${busy ? "disabled" : ""}>${sent ? "Insert again" : "Insert"}</button>` : ""}
          ${q.stage === "failed" ? `<button class="pri" data-a="retry">Try again</button>` : ""}
          <button class="gh" data-a="rm">Remove</button>
        </div></div></div>`;
  }

  let painted = "";
  let openList = false;
  function render() {
    if (!view) return;
    $("name").textContent = view.profile || "MultiFace";
    const list = [...view.view.queue].reverse();
    const cur = find(inBox || mine);
    const rest = list.filter((q) => q !== cur);
    const waiting = rest.filter((q) => !q.uploaded.includes(DEST));
    const html =
      (cur ? current(cur) : "") +
      (cur
        ? rest.length
          ? `<details ${openList ? "open" : ""}><summary>Other videos (${rest.length})</summary>${rest.slice(0, 30).map(row).join("")}</details>`
          : ""
        : waiting.length
          ? waiting.slice(0, 30).map(row).join("")
          : `<div class="msg">No video is waiting.<br><br>Open your office's account on Instagram or TikTok and choose YouTube or Facebook on a video. It comes here by itself.</div>`);
    // Redraw only what changed, so a click never lands on a new button.
    if (html === painted) return;
    painted = html;
    $("list").innerHTML = html;
    const d = root.querySelector("details");
    if (d) d.ontoggle = () => (openList = d.open);
    root.querySelectorAll("[data-id]").forEach((el) => {
      const id = el.dataset.id;
      el.querySelectorAll("button").forEach((b) => {
        b.onclick = () => action(b.dataset, id);
      });
    });
    for (const q of list) {
      if (!q.thumb_file || thumbs[q.id] !== undefined) continue;
      thumbs[q.id] = null;
      ask({ t: "thumb", id: q.id })
        .then((r) => {
          thumbs[q.id] = r.url;
          const img = root.querySelector(`img[data-th="${CSS.escape(q.id)}"]`);
          if (r.url && img) img.src = r.url;
        })
        .catch(() => {});
    }
  }

  const chosen = {};
  function title(q) {
    if (isYT) return q.title;
    return chosen[q.id] || q.facebook_title || q.title;
  }
  function description(q) {
    const d = isYT ? q.youtube_description : q.facebook_description;
    return d || q.caption || "";
  }

  async function action(d, id) {
    const q = find(id);
    if (!q) return;
    try {
      if (d.title !== undefined) {
        const titles = isYT
          ? q.titles
          : [...new Set([q.facebook_title, ...q.titles].filter(Boolean))];
        const t = titles[Number(d.title)];
        if (isYT)
          view = { ...view, ...(await ask({ t: "title", id, title: t })) };
        else chosen[id] = t;
        render();
        if (inBox === id) await fillTitle(find(id));
        return;
      }
      if (d.a === "cd") await navigator.clipboard.writeText(description(q));
      if (d.a === "ins") await insert(q);
      if (d.a === "pub") await published(id);
      if (d.a === "retry") {
        const r = await ask({ t: "retry", id });
        if (r.error) alert(`MultiFace: ${errorText(r.error)}`);
      }
      if (d.a === "rm") view = { ...view, ...(await ask({ t: "remove", id })) };
      if (d.a === "rewrite") {
        view = { ...view, ...(await ask({ t: "rewrite", id })) };
        if (inBox === id) {
          await fillTitle(find(id));
          await fillDescription(find(id));
        }
      }
      render();
    } catch (e) {
      alert(`MultiFace: ${e.message || e}`);
    }
  }

  // ------------------------------------------------------- the upload box
  function fileInput() {
    const all = [...document.querySelectorAll('input[type="file"]')];
    return (
      all.find((i) => /video|mp4|\*/.test(i.accept || "")) || all[0] || null
    );
  }

  async function loadFile(q) {
    const parts = [];
    let start = 0;
    let total = Infinity;
    while (start < total) {
      const r = await ask({
        t: "chunk",
        id: q.id,
        start,
        end: start + CHUNK - 1,
      });
      total = r.total || 0;
      const bin = atob(r.b64);
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      parts.push(bytes);
      start += bytes.length;
      if (!bytes.length) break;
    }
    const name = (q.file || `${q.title}.mp4`).split(/[\\/]/).pop();
    return new File(parts, name, {
      type: "video/mp4",
      lastModified: Date.now(),
    });
  }

  async function waitFor(fn, ms) {
    const until = Date.now() + ms;
    while (Date.now() < until) {
      const v = fn();
      if (v) return v;
      await sleep(250);
    }
    return null;
  }

  function typeInto(el, text) {
    if (!el) return false;
    el.focus();
    if (el.isContentEditable) {
      document.execCommand("selectAll", false);
      document.execCommand("insertText", false, text);
    } else {
      const proto =
        el.tagName === "TEXTAREA"
          ? HTMLTextAreaElement.prototype
          : HTMLInputElement.prototype;
      const setter = Object.getOwnPropertyDescriptor(proto, "value").set;
      setter.call(el, text);
      el.dispatchEvent(new Event("input", { bubbles: true }));
      el.dispatchEvent(new Event("change", { bubbles: true }));
    }
    return true;
  }

  const clean = (t) => t.replace(/[<>]/g, "");
  const textOf = (el) =>
    (el.isContentEditable ? el.textContent : el.value).trim();

  // Types it, and again if the page puts its own text back: Studio names the
  // video after the file a moment after the file arrives.
  async function put(find, text, wait) {
    const el = await waitFor(find, wait);
    if (!el) return false;
    for (let i = 0; i < 4; i++) {
      await sleep(i ? 1200 : 700);
      const now = find();
      if (!now) return false;
      if (textOf(now).replace(/\s+/g, " ") === text.trim().replace(/\s+/g, " "))
        return true;
      typeInto(now, text);
    }
    return true;
  }

  const FIELDS = isYT
    ? {
        title: () => document.querySelector("#title-textarea #textbox"),
        description: () =>
          document.querySelector("#description-textarea #textbox"),
      }
    : {
        title: () =>
          document.querySelector('input[placeholder*="title" i]') ||
          document.querySelector('textarea[placeholder*="title" i]'),
        description: () =>
          [
            ...document.querySelectorAll(
              '[contenteditable="true"][role="textbox"]',
            ),
          ].find((e) =>
            /describe|viewers|about/i.test(
              e.getAttribute("aria-label") ||
                e.getAttribute("aria-placeholder") ||
                e.textContent ||
                "",
            ),
          ) || document.querySelector('textarea[placeholder*="about" i]'),
      };
  const fillTitle = (q, wait = 5000) =>
    put(FIELDS.title, clean(title(q)).slice(0, isYT ? 100 : 255), wait);
  const fillDescription = (q, wait = 5000) =>
    put(FIELDS.description, clean(description(q)).slice(0, 4900), wait);

  // Groq may still be writing when the file is already in the box: give it a
  // moment, then use what is there.
  async function withTitles(q) {
    const until = Date.now() + 20000;
    let now = find(q.id) || q;
    while (view.view.has_groq_key && !now.ai_text && Date.now() < until) {
      await sleep(800);
      if (!(await refresh())) break;
      now = find(q.id) || now;
    }
    return now;
  }

  async function insert(q) {
    if (busy) return;
    const input = await waitFor(fileInput, 1500);
    if (!input) {
      // No upload box on this page: open one for this video.
      await ask({ t: "open-upload", dest: DEST, id: q.id });
      return;
    }
    busy = q.id;
    render();
    try {
      const file = await loadFile(q);
      const dt = new DataTransfer();
      dt.items.add(file);
      const box = fileInput() || input;
      box.files = dt.files;
      box.dispatchEvent(new Event("input", { bubbles: true }));
      box.dispatchEvent(new Event("change", { bubbles: true }));
      inBox = q.id;
      mine = null;
      videoLink = "";
      ask({ t: "mine-done" }).catch(() => {});
      const marked = await ask({ t: "mark", id: q.id, dest: DEST, on: true });
      view = { ...view, ...marked };
      busy = null;
      render();
      await waitFor(FIELDS.title, 60000);
      const best = await withTitles(q);
      await fillTitle(best);
      await fillDescription(best);
    } catch (e) {
      busy = null;
      render();
      alert(`MultiFace: ${e.message || e}`);
    }
  }

  async function published(id) {
    await ask({ t: "published", id, dest: DEST, url: videoLink });
    await refresh();
  }

  // Studio shows the video's link while it uploads, and a "published" box at
  // the end. That box makes the line in MultiFace's record.
  function watchPublish() {
    if (!isYT || !inBox) return;
    const link = [
      ...document.querySelectorAll(
        "ytcp-uploads-dialog a[href], ytcp-video-share-dialog a[href], ytcp-video-info a[href]",
      ),
    ]
      .map((a) => a.href)
      .find((h) => /youtu\.be\/|\/shorts\/|watch\?v=/.test(h));
    if (link) videoLink = link;
    const end = document.querySelector(
      "ytcp-video-share-dialog, ytcp-uploads-still-processing-dialog",
    );
    const q = find(inBox);
    if (end?.offsetParent !== null && end && q && !q.published.includes(DEST)) {
      const id = inBox;
      published(id).catch(() => {});
    }
  }

  // ----------------------------------------------------------------- loop
  async function refresh() {
    try {
      view = await ask({ t: "queue" });
      render();
      return true;
    } catch (e) {
      painted = "";
      $("list").innerHTML = `<div class="msg">${esc(e.message || e)}</div>`;
      return false;
    }
  }

  let shown = false;
  let trying = false;
  async function tick() {
    if (!panelPage()) {
      if (shown) {
        host.remove();
        shown = false;
      }
      return;
    }
    if (!shown) {
      document.documentElement.appendChild(host);
      shown = true;
      applyCollapsed();
      ask({
        t: "login",
        site: isYT ? "youtube" : "facebook",
        on: !/\/login/.test(location.pathname),
      }).catch(() => {});
    }
    if (!mine && !inBox) {
      mine = (await ask({ t: "mine" }).catch(() => ({}))).id || null;
    }
    await refresh();
    watchPublish();
    // This tab's video goes in by itself, once, as soon as it is ready.
    const q = find(mine);
    if (q && isReady(q) && !busy && !trying && fileInput()) {
      trying = true;
      await insert(q);
      trying = false;
    }
  }
  (async () => {
    for (;;) {
      if (document.visibilityState === "visible" || mine) await tick();
      await sleep(mine ? 1000 : 2500);
    }
  })();
})();
