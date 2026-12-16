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
