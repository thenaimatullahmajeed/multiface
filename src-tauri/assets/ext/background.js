// MultiFace profile extension: the worker. It talks to the MultiFace app on
// this PC for the page scripts, which can't reach 127.0.0.1 themselves, and
// carries the one video the person clicked from Instagram or TikTok to the
// app.
const CFG = __MF_CONFIG__;

const UPLOAD_PAGE = {
  youtube: "https://www.youtube.com/upload",
  facebook: "https://business.facebook.com/latest/reels_composer",
};

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function toB64(bytes) {
  let s = "";
  for (let i = 0; i < bytes.length; i += 0x8000) {
    s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  }
  return btoa(s);
}

async function app(path, body) {
  let r;
  try {
    r = await fetch(`${CFG.base}${path}`, {
      method: body === undefined ? "GET" : "POST",
      body,
      cache: "no-store",
    });
  } catch (_) {
    throw new Error("The MultiFace app is closed. Open it, then try again.");
  }
  if (!r.ok) {
    // The app marks its answers; anything else came from something in
    // between (a proxy or a filter), not from MultiFace.
    throw new Error(
      r.headers.get("X-MultiFace")
        ? r.status === 403
          ? "MultiFace does not know this profile. Close and open the profile once."
          : `MultiFace could not do that (${r.status}).`
        : `Something between the browser and MultiFace blocked it (${r.status}).`,
    );
  }
  return r;
}
const appJson = async (path, body) => (await app(path, body)).json();
const enc = encodeURIComponent;

// ---------------------------------------------------- the clicked video

const active = new Set();
// Videos this run of the worker has taken on, so its own start-up check never
// calls one of them cut off.
const own = new Set();

// Reads the file from the site's file server and hands it to the app. The
// steady small calls also keep this worker awake until it is done.
async function transfer(item, tab) {
  if (active.has(item.id)) return;
  active.add(item.id);
  const awake = setInterval(() => chrome.runtime.getPlatformInfo(), 15000);
  try {
    if (item.thumb) {
      fetch(item.thumb)
        .then((r) => (r.ok ? r.arrayBuffer() : null))
        .then(
          (b) => b && app(`thumb/${enc(item.id)}`, toB64(new Uint8Array(b))),
        )
        .catch(() => {});
    }
    let blob = null;
    let reason = "";
    for (let attempt = 0; attempt < 3 && !blob; attempt++) {
      if (attempt) await sleep(2000 * attempt);
      try {
        blob = await download(item);
      } catch (e) {
        reason = String(e?.message || e);
        // A refusal is an answer, not a hiccup: stop there.
        if (/^http 4/.test(reason)) break;
      }
    }
    // TikTok may hand a file only to its own page: the open page gets one try.
    if (!blob && item.source === "tiktok" && tab)
      blob = await throughPage(item, tab.id).catch((e) => {
        reason = String(e?.message || e);
        return null;
      });
    if (!blob) {
      await app(`failed/${enc(item.id)}`, reason || "download");
      return;
    }
    await app(`video/${enc(item.id)}`, blob);
  } catch (e) {
    await app(`failed/${enc(item.id)}`, String(e?.message || e)).catch(
      () => {},
    );
  } finally {
    clearInterval(awake);
    active.delete(item.id);
  }
}

async function download(item) {
  // TikTok gives a file only with the cookie its page set.
  const r = await fetch(item.video_url, { credentials: "include" });
  if (!r.ok) throw new Error(`http ${r.status}`);
  const total = Number(r.headers.get("content-length")) || 0;
  const reader = r.body.getReader();
  const parts = [];
  let got = 0;
  let last = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    parts.push(value);
    got += value.length;
    if (total && (got - last > total / 25 || got === total)) {
      last = got;
      app(`progress/${enc(item.id)}`, String(got / total)).catch(() => {});
    }
  }
  if (!got || (total && got < total)) throw new Error("cut short");
  return new Blob(parts);
}

async function throughPage(item, tabId) {
  const page = async (m) => {
    const r = await chrome.tabs.sendMessage(tabId, m);
    if (!r?.ok) throw new Error(r?.error || "no answer");
    return r.v;
  };
  const { size } = await page({ t: "page-video", url: item.video_url });
  const parts = [];
  for (let at = 0; at < size; ) {
    const bin = atob(await page({ t: "page-part", at }));
    if (!bin.length) throw new Error("cut short");
    parts.push(Uint8Array.from(bin, (c) => c.charCodeAt(0)));
    at += bin.length;
    app(`progress/${enc(item.id)}`, String(at / size)).catch(() => {});
  }
  page({ t: "page-end" }).catch(() => {});
  return new Blob(parts);
}

// Which video each upload tab was opened for.
async function assign(tabId, id) {
  const { tabs = {} } = await chrome.storage.session.get("tabs");
  if (id) tabs[tabId] = id;
  else delete tabs[tabId];
  await chrome.storage.session.set({ tabs });
}
async function assigned(tabId) {
  const { tabs = {} } = await chrome.storage.session.get("tabs");
  return tabs[tabId] || null;
}
chrome.tabs.onRemoved.addListener((tabId) => assign(tabId, null));

async function openUpload(dest, id, from) {
  const list = dest === "both" ? ["youtube", "facebook"] : [dest];
  for (const [i, d] of list.entries()) {
    const tab = await chrome.tabs.create({
      url: UPLOAD_PAGE[d] || UPLOAD_PAGE.youtube,
      active: i === 0,
      ...(from ? { openerTabId: from.id, index: from.index + 1 + i } : {}),
    });
    await assign(tab.id, id);
  }
}

async function send(item, dest, from) {
  own.add(item.id);
  const r = await appJson("pick", JSON.stringify(item));
  if (!r.ok) return { ok: false, error: r.error };
  await chrome.storage.session.set({ [`item:${item.id}`]: item });
  if (r.download) transfer(item, from);
  await openUpload(dest, item.id, from);
  return { ok: true };
}

// ---------------------------------------------------- requests from pages

async function handle(m, sender) {
  switch (m.t) {
    case "queue":
      return appJson("queue");
    case "send":
      return send(m.item, m.dest, sender.tab);
    case "account-add":
      return appJson(`account/${enc(m.user)}`, "");
    case "login":
      return appJson(`login/${m.site}/${m.on ? 1 : 0}`, "");
    case "mine":
      return { id: sender.tab ? await assigned(sender.tab.id) : null };
    case "mine-done":
      if (sender.tab) await assign(sender.tab.id, null);
      return {};
    case "open-upload":
      await openUpload(m.dest, m.id, sender.tab);
      return {};
    case "retry": {
      const key = `item:${m.id}`;
      const item = (await chrome.storage.session.get(key))[key];
      if (!item)
        return {
          ok: false,
          error: "Open the video on the site and click the button again.",
        };
      own.add(item.id);
      const r = await appJson("pick", JSON.stringify(item));
      if (!r.ok) return { ok: false, error: r.error };
      if (r.download) {
        const { url } = sender.tab || {};
        transfer(item, /tiktok\.com/.test(url || "") ? sender.tab : null);
      }
      return { ok: true };
    }
    case "chunk": {
      const r = await fetch(`${CFG.base}file/${enc(m.id)}`, {
        headers: { Range: `bytes=${m.start}-${m.end}` },
        cache: "no-store",
      });
      if (!r.ok) throw new Error(`The file is not ready (${r.status})`);
      const range = r.headers.get("Content-Range") || "";
      const total = Number(
        range.split("/")[1] || r.headers.get("Content-Length") || 0,
      );
      return { b64: toB64(new Uint8Array(await r.arrayBuffer())), total };
    }
    case "thumb": {
      const r = await fetch(`${CFG.base}thumb/${enc(m.id)}`);
      if (!r.ok) return { url: null };
      const bytes = new Uint8Array(await r.arrayBuffer());
      return { url: `data:image/jpeg;base64,${toB64(bytes)}` };
    }
    case "mark":
      return appJson(`mark/${enc(m.id)}/${m.dest}/${m.on ? 1 : 0}`, "");
    case "published":
      return appJson(`published/${enc(m.id)}/${m.dest}`, m.url || "");
    case "title":
      return appJson(`title/${enc(m.id)}`, m.title);
    case "rewrite":
      return appJson(`rewrite/${enc(m.id)}`, "");
    case "remove":
      return appJson(`remove/${enc(m.id)}`, "");
  }
  throw new Error("unknown request");
}

chrome.runtime.onMessage.addListener((msg, sender, reply) => {
  handle(msg, sender).then(
    (v) => reply({ ok: true, v }),
    (e) => reply({ ok: false, error: String(e?.message || e) }),
  );
  return true;
});

// A download this worker was doing when the browser stopped it can't go on:
// say so, and one click starts it again.
(async () => {
  try {
    const { view } = await appJson("queue");
    for (const q of view.queue) {
      if (["waiting", "downloading"].includes(q.stage) && !own.has(q.id))
        await app(`failed/${enc(q.id)}`, "worker restarted");
    }
  } catch (_) {
    /* the app may be closed */
  }
})();
