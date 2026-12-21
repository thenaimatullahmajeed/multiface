// MultiFace Repost panel inside YouTube Studio and Facebook's reel composer.
// Today's videos come ready from the MultiFace app; "Insert" puts one into
// the upload box and fills the title and description. Publishing stays
// with the person.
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
    .pri{background:#7c5cff;color:#fff}.pri:disabled{opacity:.45;cursor:default}
    .gh{background:#232838;color:#dde}
    .it{display:flex;gap:10px;padding:10px 12px;border-bottom:1px solid #1d2130}
    .th{width:54px;height:86px;border-radius:8px;background:#232838;object-fit:cover;flex:none}
    .t{font-weight:600;line-height:1.3;margin-bottom:4px;word-break:break-word}
    .m{color:#99a;font-size:11px;margin-bottom:6px}
    .row{display:flex;gap:6px;flex-wrap:wrap}
    .ok{color:#3ddc97}.wait{color:#f5a524}.bad{color:#ff6b7a}
    .bar{height:5px;background:#232838;border-radius:4px;overflow:hidden;margin:4px 0}
    .bar i{display:block;height:100%;background:#7c5cff}
    .pill{position:fixed;top:72px;right:12px;background:#7c5cff;color:#fff;border-radius:20px;padding:8px 12px;font-weight:700;cursor:pointer;box-shadow:0 6px 20px rgba(0,0,0,.4)}
    .msg{padding:10px 12px;color:#bbc}
  </style>
  <div class="pill" id="pill" style="display:none">MF ▸ Videos</div>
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
  const thumbs = {};

  function items() {
    if (!view) return [];
    const s = view.view.settings;
    const dests = [s.youtube && "youtube", s.facebook && "facebook"].filter(
      Boolean,
    );
    return view.view.queue.filter(
      (q) => !dests.every((d) => q.uploaded.includes(d)),
    );
  }

  // The app's error codes, in words (the same text as in the app).
  const ERRORS = {
    MULTIFACE_REPOST_ACCOUNT_NOT_FOUND: "That account was not found.",
    MULTIFACE_REPOST_NOT_SIGNED_IN:
      "Sign in to Instagram/TikTok in this profile, then it starts by itself.",
    MULTIFACE_REPOST_PRIVATE:
      "That account is private. Follow it from the signed-in account first.",
    MULTIFACE_REPOST_FETCH_BLOCKED:
      "Instagram/TikTok did not give the posts right now. It tries again by itself.",
    MULTIFACE_REPOST_NOTHING_FOUND: "No videos found on that account.",
    MULTIFACE_REPOST_WAIT_BROWSER: "Getting today's videos…",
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

  function render() {
    if (!view) return;
    $("name").textContent = view.profile || "MultiFace";
    const list = items();
    if (!view.view.settings.enabled) {
      $("list").innerHTML =
        `<div class="msg">Repost is off for this profile. Turn it on in MultiFace → profile → MultiFace tab.</div>`;
      return;
    }
    const p = view.view.progress || {};
    const err = view.view.last_error;
    const active = ["checking", "reading", "preparing"].includes(p.stage);
    const label = {
      checking: "Finding the account…",
      reading: `Reading posts… page ${Math.min((p.done || 0) + 1, p.total || 1)} of ${p.total || 1} · ${p.posts || 0} videos found`,
      preparing: `Preparing videos ${p.done} of ${p.total} (download → clean → check)`,
    }[p.stage];
    const bar = label
      ? `<div class="msg"><span class="wait">${esc(label)}</span> <small>${p.percent || 0}%</small><div class="bar"><i style="width:${Math.max(p.percent || 0, 4)}%"></i></div></div>`
      : "";
    const errMsg =
      err && !active ? `<div class="msg bad">${esc(errorText(err))}</div>` : "";
    if (!list.length) {
      const allDone = view.view.queue.length > 0;
      $("list").innerHTML =
        bar ||
        errMsg ||
        (allDone
          ? `<div class="msg">All done for today ✓<br><br><button class="gh" id="rf">Check for new videos</button></div>`
          : `<div class="msg">No videos yet. MultiFace is getting today's videos from the office account…<br><br><button class="gh" id="rf">Get them now</button></div>`);
      const rf = $("rf");
      if (rf) rf.onclick = () => ask({ t: "refresh" }).catch(() => {});
      return;
    }
    const head = bar + errMsg;
    $("list").innerHTML =
      head +
      list
        .map((q) => {
          const ready = q.stage === "ready" && q.checker_ok;
          const done = q.uploaded.includes(DEST);
          const status = ready
            ? `<span class="ok">✓ Ready · clean</span>`
            : q.stage === "failed"
              ? `<span class="bad">${esc(q.error || "Failed")}</span>`
              : q.stage === "downloading"
                ? `<span class="wait">Downloading ${Math.round(q.progress * 100)}%</span><div class="bar"><i style="width:${Math.round(q.progress * 100)}%"></i></div>`
                : `<span class="wait">${q.stage === "cleaning" ? "Cleaning…" : "Waiting…"}</span>`;
          return `<div class="it" data-id="${esc(q.id)}">
          <img class="th" data-th="${esc(q.id)}" ${thumbs[q.id] ? `src="${thumbs[q.id]}"` : ""}>
          <div style="min-width:0;flex:1">
            <div class="t">${esc(q.title)}</div>
            <div class="m">${q.views.toLocaleString()} views · ${Math.round(q.duration_s)}s</div>
            <div class="m">${status}${done ? ` · <span class="ok">${isYT ? "YT" : "FB"} done</span>` : ""}</div>
            <div class="row">
              <button class="pri" data-a="ins" ${ready && !busy ? "" : "disabled"}>${busy === q.id ? "Inserting…" : done ? "Insert again" : "Insert"}</button>
              <button class="gh" data-a="ct">Copy title</button>
              <button class="gh" data-a="cd">Copy description</button>
              ${done ? `<button class="gh" data-a="undo">Undo done</button>` : ""}
            </div>
          </div></div>`;
        })
        .join("");
    root.querySelectorAll(".it").forEach((el) => {
      const q = list.find((x) => x.id === el.dataset.id);
      el.querySelectorAll("button").forEach((b) => {
        b.onclick = () => action(b.dataset.a, q);
      });
    });
    list.forEach((q) => {
      if (thumbs[q.id] || thumbs[q.id] === null) return;
      thumbs[q.id] = null;
      ask({ t: "thumb", id: q.id })
        .then((r) => {
          if (r.url) {
            thumbs[q.id] = r.url;
            const img = root.querySelector(
              `img[data-th="${CSS.escape(q.id)}"]`,
            );
            if (img) img.src = r.url;
          }
        })
        .catch(() => {});
    });
  }

  function title(q) {
    return isYT ? q.title : q.facebook_title || q.title;
  }
  function description(q) {
    const d = isYT ? q.youtube_description : q.facebook_description;
    return d || q.caption || "";
  }

  async function action(a, q) {
    if (a === "ct") return navigator.clipboard.writeText(title(q));
    if (a === "cd") return navigator.clipboard.writeText(description(q));
    if (a === "undo") {
      view = {
        ...view,
        ...(await ask({ t: "mark", id: q.id, dest: DEST, on: false })),
      };
      return render();
    }
    if (a === "ins") return insert(q);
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

  async function fillYouTube(q) {
    const t = await waitFor(
      () => document.querySelector("#title-textarea #textbox"),
      30000,
    );
    if (t) {
      await sleep(600);
      typeInto(t, title(q).slice(0, 100));
    }
    const d = await waitFor(
      () => document.querySelector("#description-textarea #textbox"),
      5000,
    );
    if (d) typeInto(d, description(q).slice(0, 4900));
    const kids = await waitFor(
      () =>
        document.querySelector(
          'tp-yt-paper-radio-button[name="VIDEO_MADE_FOR_KIDS_NOT_MFK"]',
        ),
      5000,
    );
    if (kids && kids.getAttribute("aria-checked") !== "true") kids.click();
    // Choose Public when the Visibility step comes up.
    waitFor(
      () => document.querySelector('tp-yt-paper-radio-button[name="PUBLIC"]'),
      600000,
    ).then((pub) => {
      if (pub && pub.getAttribute("aria-checked") !== "true") pub.click();
    });
  }

  async function fillFacebook(q) {
    const t = await waitFor(
      () =>
        document.querySelector('input[placeholder*="title" i]') ||
        document.querySelector('textarea[placeholder*="title" i]'),
      20000,
    );
    if (t) typeInto(t, title(q).slice(0, 255));
    const d = await waitFor(
      () =>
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
      5000,
    );
    if (d) typeInto(d, description(q));
  }

  async function insert(q) {
    if (busy) return;
    let input = fileInput();
    if (!input && isYT) {
      // Open the upload dialog, then come back to this video.
      sessionStorage.setItem("mf_pending", q.id);
      location.href = "https://www.youtube.com/upload";
      return;
    }
    if (!input) {
      input = await waitFor(fileInput, 8000);
      if (!input) {
        alert(
          "MultiFace: the upload box was not found on this page. Open the reel composer first.",
        );
        return;
      }
    }
    busy = q.id;
    render();
    try {
      const file = await loadFile(q);
      const dt = new DataTransfer();
      dt.items.add(file);
      input.files = dt.files;
      input.dispatchEvent(new Event("input", { bubbles: true }));
      input.dispatchEvent(new Event("change", { bubbles: true }));
      const marked = await ask({ t: "mark", id: q.id, dest: DEST, on: true });
      view = { ...view, ...marked };
      busy = null;
      render();
      if (isYT) await fillYouTube(q);
      else await fillFacebook(q);
    } catch (e) {
      busy = null;
      render();
      alert(`MultiFace: ${e.message || e}`);
    }
  }

  // ----------------------------------------------------------------- loop
  async function refresh() {
    try {
      view = await ask({ t: "queue" });
      render();
    } catch (e) {
      $("list").innerHTML =
        `<div class="msg">MultiFace app is not reachable. Keep MultiFace open.<br><small>${esc(e.message || e)}</small></div>`;
    }
  }

  async function autoInsert() {
    // A video waiting from a click before the upload dialog opened.
    const pending = sessionStorage.getItem("mf_pending");
    if (pending) {
      sessionStorage.removeItem("mf_pending");
      const input = await waitFor(fileInput, 20000);
      const q = view?.view.queue.find((x) => x.id === pending);
      if (input && q) return insert(q);
    }
    // On a fresh upload page, the next ready video goes in by itself.
    if (sessionStorage.getItem("mf_auto_done") === location.pathname) return;
    const input = await waitFor(fileInput, isYT ? 15000 : 20000);
    if (!input || !view) return;
    const next = items().find(
      (q) => q.stage === "ready" && q.checker_ok && !q.uploaded.includes(DEST),
    );
    if (next && view.view.settings.enabled) {
      sessionStorage.setItem("mf_auto_done", location.pathname);
      insert(next);
    }
  }

  let shown = false;
  async function tick() {
    if (panelPage()) {
      if (!shown) {
        document.documentElement.appendChild(host);
        shown = true;
        applyCollapsed();
        await refresh();
        autoInsert();
      } else {
        refresh();
      }
    } else if (shown) {
      host.remove();
      shown = false;
    }
  }
  tick();
  setInterval(tick, 3000);
})();
