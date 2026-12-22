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
// Reading the office account inside this browser. Instagram and TikTok
// refuse the app's own requests, but answer this profile's browser normally
// (same sign-in, same address, same browser). The app asks through
// `job-wait`; nothing is posted or clicked anywhere. Each step is reported
// to the app, which shows it as a progress bar.

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function report(p) {
  try {
    await fetch(`${CFG.base}progress`, {
      method: "POST",
      body: JSON.stringify(p),
    });
  } catch (_) {}
}

async function post(path, body) {
  await fetch(`${CFG.base}${path}`, {
    method: "POST",
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

// A tab of the site: one that is open already, or one opened in the
// background for this job and closed after it.
async function withSiteTab(origin, path, work) {
  const tabs = await chrome.tabs.query({ url: `${origin}/*` });
  let tab = tabs.find((t) => t.status === "complete");
  let made = false;
  if (!tab) {
    tab = await chrome.tabs.create({ url: `${origin}${path}`, active: false });
    made = true;
    for (let i = 0; i < 60; i++) {
      await sleep(1000);
      const t = await chrome.tabs.get(tab.id).catch(() => null);
      if (!t) break;
      if (t.status === "complete") {
        await sleep(2000);
        break;
      }
    }
  }
  const run = async (func, args) => {
    const [res] = await chrome.scripting.executeScript({
      target: { tabId: tab.id },
      func,
      args,
    });
    return res ? res.result : null;
  };
  try {
    return await work(run);
  } finally {
    if (made) chrome.tabs.remove(tab.id).catch(() => {});
  }
}

// Runs inside an instagram.com page: finds the account by three ways, as
// Instagram answers one and not another depending on the day and session.
async function igLookup(user) {
  const signedIn = /ds_user_id=/.test(document.cookie);
  const csrf = (document.cookie.match(/csrftoken=([^;]+)/) || [])[1] || "";
  const headers = {
    "x-ig-app-id": "936619743392459",
    "x-csrftoken": csrf,
    "x-requested-with": "XMLHttpRequest",
  };
  const notes = [];
  const getJson = async (url) => {
    try {
      const r = await fetch(url, { headers, credentials: "include" });
      const login = /\/accounts\/login|\/challenge/.test(r.url);
      let v = null;
      try {
        v = await r.json();
      } catch (_) {}
      notes.push(
        `${url.split("?")[0].split("/").slice(-3).join("/")}=${r.status}${login ? "L" : ""}${v ? "" : "~"}`,
      );
      return { status: r.status, login, v };
    } catch (e) {
      notes.push(`err:${e}`);
      return { status: 0, login: false, v: null };
    }
  };
  const done = (account) => ({ account, detail: notes.join(" ") });

  const a = await getJson(
    `/api/v1/users/web_profile_info/?username=${encodeURIComponent(user)}`,
  );
  const u = a.v?.data?.user;
  if (u?.id) {
    return done({
      found: true,
      id: String(u.id),
      full_name: u.full_name || "",
      posts: u.edge_owner_to_timeline_media?.count || 0,
      is_private: !!u.is_private,
      followed: !!u.followed_by_viewer,
    });
  }
  const b = await getJson(
    `/web/search/topsearch/?context=blended&query=${encodeURIComponent(user)}&include_reel=false`,
  );
  const hit = (b.v?.users || [])
    .map((x) => x.user)
    .find((x) => x && String(x.username).toLowerCase() === user);
  if (hit) {
    return done({
      found: true,
      id: String(hit.pk || hit.pk_id || hit.id),
      full_name: hit.full_name || "",
      posts: 0,
      is_private: !!hit.is_private,
      followed: !!hit.friendship_status?.following,
    });
  }
  let page = { status: 0, html: "" };
  try {
    const r = await fetch(`/${encodeURIComponent(user)}/`, {
      credentials: "include",
    });
    page = {
      status: r.status,
      html: await r.text(),
      login: /\/accounts\/login/.test(r.url),
    };
    notes.push(`page=${r.status}${page.login ? "L" : ""}`);
  } catch (e) {
    notes.push(`page-err:${e}`);
  }
  const id =
    (page.html.match(/"profile_id":"(\d+)"/) || [])[1] ||
    (page.html.match(
      new RegExp(`"id":"(\\d+)","username":"${user.replace(/\./g, "\\.")}"`),
    ) || [])[1];
  if (id) {
    return done({
      found: true,
      id,
      full_name: "",
      posts: 0,
      is_private: false,
      followed: false,
    });
  }
  if (!signedIn || a.login || b.login || page.login)
    return done({ error: "not_signed_in" });
  if (a.status === 429 || b.status === 429) return done({ error: "blocked" });
  if (a.status === 404 || page.status === 404 || (a.v && !u))
    return done({ error: "not_found" });
  return done({ error: "blocked" });
}

// Runs inside an instagram.com page: one page of the account's posts.
async function igPage(id, user, maxId) {
  const csrf = (document.cookie.match(/csrftoken=([^;]+)/) || [])[1] || "";
  const headers = {
    "x-ig-app-id": "936619743392459",
    "x-csrftoken": csrf,
    "x-requested-with": "XMLHttpRequest",
  };
  const q = `count=12${maxId ? `&max_id=${encodeURIComponent(maxId)}` : ""}`;
  const urls = [
    `/api/v1/feed/user/${id}/?${q}`,
    `/api/v1/feed/user/${encodeURIComponent(user)}/username/?${q}`,
  ];
  let v = null;
  let status = 0;
  for (const url of urls) {
    try {
      const r = await fetch(url, { headers, credentials: "include" });
      status = r.status;
      if (r.ok) v = await r.json();
    } catch (_) {}
    if (v?.items) break;
  }
  // The Reels tab's own request: what the site itself uses to list videos.
  if (!v?.items) {
    try {
      const body = new URLSearchParams({
        target_user_id: id,
        page_size: "12",
        include_feed_video: "true",
      });
      if (maxId) body.set("max_id", maxId);
      const r = await fetch("/api/v1/clips/user/", {
        method: "POST",
        headers: {
          ...headers,
          "content-type": "application/x-www-form-urlencoded",
        },
        body,
        credentials: "include",
      });
      status = r.status;
      if (r.ok) {
        const c = await r.json();
        v = {
          items: (c.items || []).map((x) => x.media).filter(Boolean),
          more_available: !!c.paging_info?.more_available,
          next_max_id: c.paging_info?.max_id || "",
        };
      }
    } catch (_) {}
  }
  // The Reels tab's own request: what the site itself uses to list videos.
  if (!v?.items) {
    try {
      const body = new URLSearchParams({
        target_user_id: id,
        page_size: "12",
        include_feed_video: "true",
      });
      if (maxId) body.set("max_id", maxId);
      const r = await fetch("/api/v1/clips/user/", {
        method: "POST",
        headers: {
          ...headers,
          "content-type": "application/x-www-form-urlencoded",
        },
        body,
        credentials: "include",
      });
      status = r.status;
      if (r.ok) {
        const c = await r.json();
        v = {
          items: (c.items || []).map((x) => x.media).filter(Boolean),
          more_available: !!c.paging_info?.more_available,
          next_max_id: c.paging_info?.max_id || "",
        };
      }
    } catch (_) {}
  }
  if (!v?.items) return { error: "blocked", detail: `feed=${status}` };
  const items = [];
  for (const it of v.items) {
    const media =
      it.media_type === 8
        ? (it.carousel_media || []).find((c) => c.media_type === 2)
        : it;
    if (media?.media_type !== 2 || !media.video_versions?.[0]) continue;
    items.push({
      // `pk` is too big for a JS number; `id` is "<pk>_<owner>" as text.
      id: `ig_${String(it.id || it.pk).split("_")[0]}`,
      posted_at: it.taken_at || 0,
      views:
        it.play_count ||
        it.ig_play_count ||
        it.view_count ||
        media.play_count ||
        0,
      likes: it.like_count || 0,
      comments: it.comment_count || 0,
      duration_s: media.video_duration || 0,
      caption: it.caption?.text || "",
      video_url: media.video_versions[0].url,
      thumb: media.image_versions2?.candidates?.[0]?.url || "",
    });
  }
  return {
    items,
    next: v.more_available && v.next_max_id ? String(v.next_max_id) : "",
  };
}

async function instagram(job) {
  const user = (job.check || job.fetch).username;
  await report({ stage: "checking" });
  return withSiteTab("https://www.instagram.com", `/${user}/`, async (run) => {
    const look = (await run(igLookup, [user])) || {
      account: { error: "blocked" },
    };
    const acc = { username: user, ...look.account, detail: look.detail || "" };
    await post("account", {
      ...acc,
      error: acc.error ? REASON[acc.error] || REASON.blocked : null,
    });
    if (!job.fetch) return;
    if (!acc.found) {
      await post("fetch-failed", acc.error || "blocked");
      return;
    }
    if (acc.is_private && !acc.followed) {
      await post("fetch-failed", "private");
      return;
    }
    const pages = job.fetch.pages || 2;
    const all = [];
    let next = "";
    let detail = "";
    for (let p = 0; p < pages; p++) {
      await report({
        stage: "reading",
        done: p,
        total: pages,
        posts: all.length,
      });
      const r = await run(igPage, [acc.id, user, next]);
      if (!r || r.error) {
        detail = r?.detail || "";
        break;
      }
      all.push(...r.items);
      next = r.next;
      if (!next) break;
      await sleep(1500 + Math.random() * 1500);
    }
    await report({
      stage: "reading",
      done: pages,
      total: pages,
      posts: all.length,
    });
    if (all.length) await post("items", all);
    else await post("fetch-failed", detail ? "blocked" : "empty");
  });
}

// Runs inside a tiktok.com page.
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

async function tiktok(job) {
  const user = (job.check || job.fetch).username;
  await report({ stage: "checking" });
  return withSiteTab("https://www.tiktok.com", `/@${user}`, async (run) => {
    const acc = (await run(ttCheck, [user])) || {
      username: user,
      error: "blocked",
    };
    await post("account", {
      ...acc,
      error: acc.error ? REASON[acc.error] || REASON.blocked : null,
    });
    if (!job.fetch || !acc.found) {
      if (job.fetch) await post("fetch-failed", acc.error || "blocked");
      return;
    }
    await report({ stage: "reading", done: 0, total: 1, posts: 0 });
    const res = (await run(ttRead, [user, 30])) || { error: "blocked" };
    await report({
      stage: "reading",
      done: 1,
      total: 1,
      posts: res.items?.length || 0,
    });
    if (res.items?.length) await post("items", res.items);
    else await post("fetch-failed", res.error || "empty");
  });
}

// A video the app could not fetch itself, read here and handed over with
// its progress.
async function upload(id, url, referer) {
  const r = await fetch(url, { credentials: "include", referrer: referer });
  if (!r.ok) throw new Error(`download ${r.status}`);
  const total = Number(r.headers.get("content-length")) || 0;
  const reader = r.body.getReader();
  const chunks = [];
  let got = 0;
  let last = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    got += value.length;
    if (total && got - last > total / 20) {
      last = got;
      report({ stage: "downloading", item: id, done: got, total });
    }
  }
  const up = await fetch(`${CFG.base}video/${encodeURIComponent(id)}`, {
    method: "POST",
    body: new Blob(chunks),
  });
  if (!up.ok) throw new Error(`save ${up.status}`);
}

const REASON = {
  not_signed_in: '{"code":"MULTIFACE_REPOST_NOT_SIGNED_IN"}',
  not_found: '{"code":"MULTIFACE_REPOST_ACCOUNT_NOT_FOUND"}',
  blocked: '{"code":"MULTIFACE_REPOST_FETCH_BLOCKED"}',
  private: '{"code":"MULTIFACE_REPOST_PRIVATE"}',
};

const tried = new Set();
async function doJob(job) {
  const src = (job.check || job.fetch)?.source;
  if (job.check || job.fetch) {
    try {
      await (src === "tiktok" ? tiktok(job) : instagram(job));
    } catch (_e) {
      // The page could not be read at all (no network, site error page).
      const user = (job.check || job.fetch).username;
      if (job.check)
        await post("account", { username: user, error: REASON.blocked }).catch(
          () => {},
        );
      if (job.fetch) await post("fetch-failed", "blocked").catch(() => {});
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
}

// Always asking the app for work. The app holds each request open until
// there is some, so a job starts at once; the open request also keeps this
// worker awake. The alarm restarts the loop if the browser stopped it.
let looping = false;
async function loop() {
  if (looping) return;
  looping = true;
  try {
    for (;;) {
      let job = null;
      try {
        const r = await fetch(`${CFG.base}job-wait`, { cache: "no-store" });
        if (r.ok) job = await r.json();
      } catch (_) {}
      if (job && (job.check || job.fetch || job.downloads?.length)) {
        await doJob(job);
      } else if (!job) {
        await sleep(5000);
      }
    }
  } finally {
    looping = false;
  }
}
chrome.alarms.create("mf-job", { periodInMinutes: 0.5 });
chrome.alarms.onAlarm.addListener((a) => {
  if (a.name === "mf-job") loop();
});
chrome.runtime.onStartup.addListener(loop);
loop();
