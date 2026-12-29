// A folder that a client shares: its files with their names, also those in the
// folders inside it, and the words of small text files beside the pictures.
const row = (doc) => [...doc.querySelectorAll(".flip-entry")].map((e) => {
  const href = e.querySelector("a[href]")?.getAttribute("href") || "", folder = /\/folders\//.test(href);
  return { id: (href.match(/\/(?:folders|d)\/([\w-]{10,})/) || [])[1] || e.id.replace(/^entry-/, ""), name: (e.querySelector(".flip-entry-title")?.textContent || "").trim(), folder };
}).filter((x) => /^[\w-]{10,}$/.test(x.id));

async function words_(id) {
  const base = /google\.com$/.test(location.hostname) ? "https://drive.google.com" : location.origin;
  const r = await fetch(`${base}/uc?export=download&id=${id}`, { credentials: "include" });
  const t = r.ok ? await r.text() : "";
  return /<html/i.test(t) ? "" : t.slice(0, 3000);
}

let going = false;
visits.list = async () => {
  if (going) return;
  const all = row(document);
  if (!all.length) {
    if (/request access|need access|zugriff|accès|acceso|sign in|anmelden/i.test(words(document.body))) return tell("login", "This Google account may not open the folder");
    if (go("empty") > 8000) finish({ files: [], name: document.title });
    return;
  }
  going = true;
  try {
    const files = [];
    for (const x of all.slice(0, 600)) {
      if (!x.folder) files.push(x);
      else {
        const r = await fetch(`${location.origin}/embeddedfolderview?id=${x.id}`, { credentials: "include" });
        const inner = r.ok ? row(new DOMParser().parseFromString(await r.text(), "text/html")).filter((y) => !y.folder) : [];
        files.push({ ...x, files: inner.slice(0, 80) });
      }
    }
    let n = 0;
    const known = new Set(job.known || []);
    for (const x of files.flatMap((f) => f.files || [f])) if (/\.txt$/i.test(x.name) && !known.has(x.id) && n++ < 25) x.text = await words_(x.id).catch(() => "");
    finish({ files, name: document.title.replace(/ - Google Drive$/, "") });
  } catch (e) {
    tell("failed", "The folder could not be read: " + e);
  }
};

listen(() => {}, () => {});
