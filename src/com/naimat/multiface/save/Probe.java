package com.naimat.multiface.save;

import android.content.Intent;
import android.util.Log;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.WebExtension;

/** Test builds only: opens a page in a room and says what a site would see. */
final class Probe {
  /** Held here, or Android would clear them away in the middle. */
  private static final java.util.List<Object> held = new java.util.ArrayList<>();

  private Probe() {}

  static void run(Rooms r, Intent i) {
    if ("seal".equals(i.getAction())) {
      try {
        Log.i("Office", "sealed " + Proxy.read(i.getStringExtra("a")).seal() + " " + Proxy.read(i.getStringExtra("b")).seal());
      } catch (Exception e) {
        Log.w("Office", "seal", e);
      }
    }
    if ("probe".equals(i.getAction())) r.ready(() -> probe(r, i.getStringExtra("office"), i.getStringExtra("url")));
  }

  private static void probe(Rooms r, String office, String url) {
    r.prove(office, wrong -> {
      Log.i("Office", "prove " + office + ": " + wrong);
      GeckoSession s = r.session(office);
      s.getWebExtensionController().setMessageDelegate(r.extension, new WebExtension.MessageDelegate() {
        @Override
        public void onConnect(WebExtension.Port p) {
          p.setDelegate(new WebExtension.PortDelegate() {
            @Override
            public void onPortMessage(Object m, WebExtension.Port q) {
              Log.i("Office", "probe " + office + ": " + ((JSONObject) m).optString("probe"));
            }
          });
        }
      }, "site");
      s.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
        @Override
        public org.mozilla.geckoview.GeckoResult<String> onLoadError(GeckoSession q, String u, org.mozilla.geckoview.WebRequestError e) {
          Log.i("Office", "error " + office + ": " + u + " " + e.code + " " + e.category);
          r.ask("seen", x -> { for (int i = 0; x != null && i < x.toString().length(); i += 900) Log.i("Office", "seen " + x.toString().substring(i, Math.min(x.toString().length(), i + 900))); });
          return null;
        }
      });
      s.open(r.runtime);
      held.add(s);
      held.add(new Stage(s, "", "", false, "", null));
      s.setActive(true);
      s.loadUri(url);
    });
  }
}
