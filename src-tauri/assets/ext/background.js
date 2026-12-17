// MultiFace profile extension: talks to the MultiFace app on this PC for
// the page script, which can't reach 127.0.0.1 itself.
const CFG = __MF_CONFIG__;

function toB64(bytes) {
  let s = "";
  for (let i = 0; i < bytes.length; i += 0x8000) {
    s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  }
  return btoa(s);
}

async function handle(m) {
  const base = CFG.base;
  if (m.t === "queue") {
    const r = await fetch(`${base}queue`, { cache: "no-store" });
    if (!r.ok) {
      // Our app marks its answers; anything else came from something in
      // between (a proxy or a filter), not from MultiFace.
      throw new Error(
        r.headers.get("X-MultiFace")
          ? `MultiFace refused this profile (${r.status}). Close and open the profile once.`
          : `Something between the browser and MultiFace blocked it (${r.status}).`,
      );
    }
    return await r.json();
  }
  if (m.t === "chunk") {
    const r = await fetch(`${base}file/${encodeURIComponent(m.id)}`, {
      headers: { Range: `bytes=${m.start}-${m.end}` },
      cache: "no-store",
    });
    if (!r.ok) throw new Error(`File not ready (${r.status})`);
    const cr = r.headers.get("Content-Range") || "";
    const total = Number(
      cr.split("/")[1] || r.headers.get("Content-Length") || 0,
    );
    const bytes = new Uint8Array(await r.arrayBuffer());
    return { b64: toB64(bytes), total };
  }
  if (m.t === "thumb") {
    const r = await fetch(`${base}thumb/${encodeURIComponent(m.id)}`);
    if (!r.ok) return { url: null };
    const bytes = new Uint8Array(await r.arrayBuffer());
    return { url: `data:image/jpeg;base64,${toB64(bytes)}` };
  }
  if (m.t === "mark") {
    const r = await fetch(
      `${base}mark/${encodeURIComponent(m.id)}/${m.dest}/${m.on ? 1 : 0}`,
      { method: "POST" },
    );
    return await r.json();
  }
  if (m.t === "refresh") {
    await fetch(`${base}refresh`, { method: "POST" });
    return { ok: true };
  }
  throw new Error("unknown request");
}

chrome.runtime.onMessage.addListener((msg, _sender, reply) => {
  handle(msg).then(
    (v) => reply({ ok: true, v }),
    (e) => reply({ ok: false, error: String(e?.message ? e.message : e) }),
  );
  return true;
});

// The app reads Instagram/TikTok with this profile's own sign-in. While the
// browser runs, its cookie file is locked, so the sign-in cookies come from
// here: at start, every few minutes, and whenever they change.
async function sendCookies(domain) {
  try {
    const list = await chrome.cookies.getAll({ domain });
    const header = list.map((c) => `${c.name}=${c.value}`).join("; ");
    if (!header) return;
    await fetch(`${CFG.base}cookies/${domain}`, {
      method: "POST",
      body: header,
    });
  } catch (_) {
    /* the app may be closed */
  }
}
function sendAll() {
  sendCookies("instagram.com");
  sendCookies("tiktok.com");
}
let pending = 0;
chrome.cookies.onChanged.addListener((info) => {
  const d = info.cookie.domain.replace(/^\./, "");
  if (!/(^|\.)(instagram|tiktok)\.com$/.test(d)) return;
  clearTimeout(pending);
  pending = setTimeout(sendAll, 3000);
});
chrome.runtime.onStartup.addListener(sendAll);
chrome.runtime.onInstalled.addListener(sendAll);
chrome.alarms.create("mf-cookies", { periodInMinutes: 5 });
chrome.alarms.onAlarm.addListener((a) => {
  if (a.name === "mf-cookies") sendAll();
});
sendAll();

// ---------------------------------------------------------------------------
// Reading the office account inside this browser. Instagram and TikTok often
// refuse the app's own requests, but answer this profile's browser normally
// (same sign-in, same address, same browser). The app asks for this through
// `job`; nothing is posted or clicked anywhere.

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function siteTab(origin, path) {
  const tabs = await chrome.tabs.query({ url: `${origin}/*` });
  const ready = tabs.find((t) => t.status === "complete");
  if (ready) return { tab: ready, made: false };
  const tab = await chrome.tabs.create({
    url: `${origin}${path}`,
    active: false,
  });
  for (let i = 0; i < 60; i++) {
    await sleep(1000);
    const t = await chrome.tabs.get(tab.id).catch(() => null);
    if (!t) break;
    if (t.status === "complete") {
      await sleep(2500);
      return { tab: t, made: true };
    }
  }
  return { tab, made: true };
}

async function inTab(origin, path, func, args) {
  const { tab, made } = await siteTab(origin, path);
  try {
    const [res] = await chrome.scripting.executeScript({
      target: { tabId: tab.id },
      func,
      args,
    });
    return res ? res.result : { error: "blocked" };
  } finally {
    if (made) chrome.tabs.remove(tab.id).catch(() => {});
  }
}

// Runs inside an instagram.com page.
async function igRead(user, pages) {
  const csrf = (document.cookie.match(/csrftoken=([^;]+)/) || [])[1] || "";
  if (!/ds_user_id=/.test(document.cookie)) return { error: "not_signed_in" };
  const h = {
    "x-ig-app-id": "936619743392459",
    "x-csrftoken": csrf,
    "x-requested-with": "XMLHttpRequest",
  };
  const get = async (u) => {
    const r = await fetch(u, { headers: h, credentials: "include" });
    if (r.status === 404) return { status: 404 };
    if (!r.ok) return { status: r.status };
    try {
      return { status: 200, v: await r.json() };
    } catch (_) {
      return { status: 0 };
    }
  };
  const info = await get(
    `/api/v1/users/web_profile_info/?username=${encodeURIComponent(user)}`,
  );
  if (info.status === 404) return { error: "not_found" };
  const u = info.v?.data?.user;
  if (!u) return { error: info.status === 200 ? "not_found" : "blocked" };
  if (u.is_private && !u.followed_by_viewer) return { error: "private" };
  const out = [];
  let maxId = "";
  for (let p = 0; p < pages; p++) {
    if (p > 0)
      await new Promise((r) => setTimeout(r, 2000 + Math.random() * 2000));
    const q = await get(
      `/api/v1/feed/user/${u.id}/?count=33${maxId ? `&max_id=${maxId}` : ""}`,
    );
    if (q.status !== 200) break;
    for (const it of q.v.items || []) {
      if (it.media_type !== 2 || !it.video_versions || !it.video_versions[0])
        continue;
      out.push({
        // `pk` is too big for a JS number; `id` is "<pk>_<owner>" as text.
        id: `ig_${String(it.id || it.pk).split("_")[0]}`,
        posted_at: it.taken_at || 0,
        views: it.play_count || it.ig_play_count || it.view_count || 0,
        likes: it.like_count || 0,
        comments: it.comment_count || 0,
        duration_s: it.video_duration || 0,
        caption: it.caption?.text || "",
        video_url: it.video_versions[0].url,
        thumb: it.image_versions2?.candidates?.[0]?.url || "",
      });
    }
    if (!q.v.more_available || !q.v.next_max_id) break;
    maxId = q.v.next_max_id;
  }
  return out.length ? { items: out } : { error: "empty" };
}

// Runs inside a tiktok.com page: the account's video links, then each
// video page's own data.
async function ttRead(user, limit) {
  const parse = (html) => {
    const m = html.match(
      /id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application\/json">([\s\S]*?)<\/script>/,
    );
    if (!m) return null;
    try {
      return JSON.parse(m[1]);
    } catch (_) {
      return null;
    }
  };
  const found = new Map();
  const walk = (v) => {
    const stack = [v];
    while (stack.length) {
      const x = stack.pop();
      if (!x || typeof x !== "object") continue;
      if (x.video && x.stats && x.createTime && x.id && x.video.playAddr) {
        found.set(String(x.id), {
          id: `tt_${x.id}`,
          posted_at: Number(x.createTime) || 0,
          views: x.stats.playCount || 0,
          likes: x.stats.diggCount || 0,
          comments: x.stats.commentCount || 0,
          shares: x.stats.shareCount || 0,
          duration_s: x.video.duration || 0,
          caption: x.desc || "",
          video_url: x.video.playAddr,
          thumb: x.video.cover || "",
        });
      }
      for (const k in x) stack.push(x[k]);
    }
  };
  const page = await fetch(`/@${encodeURIComponent(user)}`, {
    credentials: "include",
  });
  if (page.status === 404) return { error: "not_found" };
  const html = await page.text();
  const data = parse(html);
  if (data) walk(data);
  const ids = new Set(
    [...html.matchAll(new RegExp(`/@${user}/video/(\\d+)`, "gi"))].map(
      (m) => m[1],
    ),
  );
  for (const a of document.querySelectorAll('a[href*="/video/"]')) {
    const m = a.href.match(/\/@([^/]+)\/video\/(\d+)/);
    if (m && m[1].toLowerCase() === user.toLowerCase()) ids.add(m[2]);
  }
  for (const id of [...ids].slice(0, limit)) {
    if (found.has(id)) continue;
    await new Promise((r) => setTimeout(r, 1200 + Math.random() * 1200));
    const r = await fetch(`/@${encodeURIComponent(user)}/video/${id}`, {
      credentials: "include",
    });
    if (!r.ok) continue;
    const d = parse(await r.text());
    if (d) walk(d);
  }
  const items = [...found.values()];
  return items.length ? { items } : { error: data ? "empty" : "blocked" };
}

async function upload(id, url, referer) {
  const r = await fetch(url, { credentials: "include", referrer: referer });
  if (!r.ok) throw new Error(`download ${r.status}`);
  const body = await r.arrayBuffer();
  const up = await fetch(`${CFG.base}video/${encodeURIComponent(id)}`, {
    method: "POST",
    body,
  });
  if (!up.ok) throw new Error(`save ${up.status}`);
}

// Runs inside an instagram.com page: is the account there?
async function igCheck(user) {
  if (!/ds_user_id=/.test(document.cookie))
    return { username: user, error: "not_signed_in" };
  const csrf = (document.cookie.match(/csrftoken=([^;]+)/) || [])[1] || "";
  const r = await fetch(
    `/api/v1/users/web_profile_info/?username=${encodeURIComponent(user)}`,
    {
      headers: {
        "x-ig-app-id": "936619743392459",
        "x-csrftoken": csrf,
        "x-requested-with": "XMLHttpRequest",
      },
      credentials: "include",
    },
  );
  if (r.status === 404) return { username: user, error: "not_found" };
  let u = null;
  try {
    u = (await r.json())?.data?.user;
  } catch (_) {}
  if (!u) return { username: user, error: r.ok ? "not_found" : "blocked" };
  return {
    username: user,
    found: true,
    full_name: u.full_name || "",
    posts: u.edge_owner_to_timeline_media?.count || 0,
    is_private: !!u.is_private,
    followed: !!u.followed_by_viewer,
  };
}

// Runs inside a tiktok.com page.
async function ttCheck(user) {
  const r = await fetch(`/@${encodeURIComponent(user)}`, {
    credentials: "include",
  });
  if (r.status === 404) return { username: user, error: "not_found" };
  const html = await r.text();
  const m = html.match(
    /id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application\/json">([\s\S]*?)<\/script>/,
  );
  let info = null;
  try {
    info = JSON.parse(m[1]).__DEFAULT_SCOPE__["webapp.user-detail"].userInfo;
  } catch (_) {}
  if (!info?.user?.uniqueId) return { username: user, error: "not_found" };
  return {
    username: user,
    found: true,
    full_name: info.user.nickname || "",
    posts: info.stats?.videoCount || 0,
    is_private: !!info.user.privateAccount,
    followed: false,
  };
}

const REASON = {
  not_signed_in: '{"code":"MULTIFACE_REPOST_NOT_SIGNED_IN"}',
  not_found: '{"code":"MULTIFACE_REPOST_ACCOUNT_NOT_FOUND"}',
  blocked: '{"code":"MULTIFACE_REPOST_FETCH_BLOCKED"}',
};

let working = false;
const tried = new Set();
async function runJob() {
  if (working) return;
  working = true;
  try {
    const r = await fetch(`${CFG.base}job`, { cache: "no-store" });
    if (!r.ok) return;
    const job = await r.json();
    if (job.check) {
      const { source, username } = job.check;
      const res =
        source === "tiktok"
          ? await inTab("https://www.tiktok.com", `/@${username}`, ttCheck, [
              username,
            ])
          : await inTab("https://www.instagram.com", `/${username}/`, igCheck, [
              username,
            ]);
      const a = res || { username, error: "blocked" };
      if (a.error) a.error = REASON[a.error] || REASON.blocked;
      await fetch(`${CFG.base}account`, {
        method: "POST",
        body: JSON.stringify(a),
      });
    }
    if (job.fetch) {
      const { source, username, pages } = job.fetch;
      const res =
        source === "tiktok"
          ? await inTab("https://www.tiktok.com", `/@${username}`, ttRead, [
              username,
              30,
            ])
          : await inTab("https://www.instagram.com", `/${username}/`, igRead, [
              username,
              pages || 2,
            ]);
      if (res?.items) {
        await fetch(`${CFG.base}items`, {
          method: "POST",
          body: JSON.stringify(res.items),
        });
      } else {
        await fetch(`${CFG.base}fetch-failed`, {
          method: "POST",
          body: res?.error || "blocked",
        });
      }
    }
    for (const d of job.downloads || []) {
      if (tried.has(d.id)) continue;
      tried.add(d.id);
      const ref = d.id.startsWith("tt_")
        ? "https://www.tiktok.com/"
        : "https://www.instagram.com/";
      await upload(d.id, d.url, ref).catch(() => tried.delete(d.id));
    }
  } catch (_) {
    /* the app may be closed; try again on the next alarm */
  } finally {
    working = false;
  }
}
chrome.alarms.create("mf-job", { periodInMinutes: 0.5 });
chrome.alarms.onAlarm.addListener((a) => {
  if (a.name === "mf-job") runJob();
});
chrome.runtime.onStartup.addListener(runJob);
setTimeout(runJob, 4000);
