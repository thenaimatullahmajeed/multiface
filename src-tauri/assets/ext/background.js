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
    if (!r.ok) throw new Error(`MultiFace answered ${r.status}`);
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
    (e) => reply({ ok: false, error: String(e && e.message ? e.message : e) }),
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
