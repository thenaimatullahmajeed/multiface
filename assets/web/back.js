// The app's hand inside the engine: it passes the app's questions on to parent.js.
function connect() {
  const app = browser.runtime.connectNative("back");
  app.onMessage.addListener(async (m) => {
    let r;
    try {
      r = { id: m.id, ok: await browser.office[m.call](...m.args) };
    } catch (e) {
      r = { id: m.id, error: String(e) };
    }
    app.postMessage(r);
  });
  app.onDisconnect.addListener(() => setTimeout(connect, 300));
}
connect();
