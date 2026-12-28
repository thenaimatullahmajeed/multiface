// The app's hand inside the engine: it passes the app's questions on to parent.js.
const asked = [];
if (browser.proxy) browser.proxy.onRequest.addListener((d) => (asked.length < 30 && asked.push([d.url.slice(0, 60), d.cookieStoreId, d.type]), undefined), { urls: ["<all_urls>"] });
else asked.push("no proxy api");
function connect() {
  const app = browser.runtime.connectNative("back");
  app.onMessage.addListener(async (m) => {
    let r;
    try {
      r = { id: m.id, ok: await browser.office[m.call](...m.args) };
      if (m.call === "seen") r.ok += JSON.stringify(asked);
    } catch (e) {
      r = { id: m.id, error: String(e) };
    }
    app.postMessage(r);
  });
  app.onDisconnect.addListener(() => setTimeout(connect, 300));
}
connect();
