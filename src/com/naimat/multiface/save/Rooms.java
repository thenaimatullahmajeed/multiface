package com.naimat.multiface.save;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.WebExtension;

/**
 * The engine of the app, in a process of its own (":web"), with one closed room
 * for each office: its own sign-ins, its own clock and its own door to the
 * internet. A room whose proxy is gone has no door at all.
 */
final class Rooms {
  static final class Room {
    final String id;
    String name = "";
    /** The file of its picture, "" when there is none. */
    String face = "";
    String sealed = "";
    String country = "";
    String zone = "";
    /** Names and addresses of its accounts, for whoever signs in. */
    JSONObject names = new JSONObject();
    JSONObject mail = new JSONObject();
    /** Sites that this office does not have. */
    JSONObject gone = new JSONObject();
    boolean proxy;
    /** Test builds only: where the copies of the sites are. */
    String test = "";
    Bridge bridge;
    /** The proxy answered from the right country at this time. */
    long proved;

    Room(String id) {
      this.id = id;
    }
  }

  private static Rooms one;

  static Rooms get(Context c) {
    if (one == null) one = new Rooms(c.getApplicationContext());
    return one;
  }

  private static final long PROOF = 10 * 60_000L;
  final Context app;
  final boolean debug;
  private final Handler main = new Handler(Looper.getMainLooper());
  final ExecutorService net = Executors.newCachedThreadPool();
  GeckoRuntime runtime;
  WebExtension extension;
  private WebExtension.Port back;
  private boolean started;
  private final List<Runnable> waiting = new ArrayList<>();
  private final Map<Integer, Consumer<Object>> asked = new HashMap<>();
  private int no;
  final Map<String, Room> rooms = new java.util.LinkedHashMap<>();

  private Rooms(Context app) {
    this.app = app;
    debug = (app.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
  }

  /** Where the main part of the app writes which offices have a room; a proxy stands in it sealed. */
  static File file(Context c) {
    return new File(c.getFilesDir(), "rooms.json");
  }

  // ------------------------------------------------------------ the engine

  private GeckoSession first;

  /** The extension of an engine that was here before may wait for a first window: it gets an empty one. */
  private void nudge() {
    if (back != null || runtime == null) return;
    Log.i("Office", "a first window");
    first = new GeckoSession();
    first.open(runtime);
    first.loadUri("about:blank");
  }

  /** Runs `then` as soon as the engine stands and every door is known to it. */
  void ready(Runnable then) {
    if (back != null && started) {
      load();
      then.run();
      return;
    }
    waiting.add(then);
    if (runtime == null) start();
  }

  private void start() {
    File f = new File(app.getFilesDir(), "engine.yaml");
    // Without an answer from parent.js everything runs into this closed door.
    String prefs = """
        prefs:
          network.proxy.type: 1
          network.proxy.http: 127.0.0.1
          network.proxy.http_port: 9
          network.proxy.ssl: 127.0.0.1
          network.proxy.ssl_port: 9
          network.proxy.no_proxies_on: ''
          network.proxy.failover_direct: false
          network.proxy.allow_bypass: false
          network.http.http3.enable: false
          network.http.speculative-parallel-limit: 0
          network.dns.disablePrefetch: true
          network.dns.disablePrefetchFromHTTPS: true
          network.prefetch-next: false
          media.peerconnection.enabled: false
          geo.enabled: false
          dom.min_background_timeout_value: 100
          dom.ipc.processCount: 8
          extensions.webextensions.background-delayed-startup: false
        """;
    try (FileOutputStream o = new FileOutputStream(f)) {
      o.write(prefs.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      Log.e("Office", "engine", e);
      return;
    }
    runtime = GeckoRuntime.create(app, new GeckoRuntimeSettings.Builder().configFilePath(f.getPath()).consoleOutput(debug).build());
    runtime
        .getWebExtensionController()
        .ensureBuiltIn("resource://android/assets/web/", "offices@naimat")
        .accept(
            x -> {
              extension = x;
              x.setMessageDelegate(
                  new WebExtension.MessageDelegate() {
                    @Override
                    public void onConnect(WebExtension.Port p) {
                      back = p;
                      p.setDelegate(answers);
                      if (first != null) first.close();
                      first = null;
                      load();
                    }
                  },
                  "back");
              main.postDelayed(this::nudge, 2500);
            },
            e -> Log.e("Office", "extension", e));
  }

  private final WebExtension.PortDelegate answers =
      new WebExtension.PortDelegate() {
        @Override
        public void onPortMessage(Object m, WebExtension.Port p) {
          if (!(m instanceof JSONObject o)) return;
          if (o.has("error")) Log.w("Office", o.optString("error"));
          Consumer<Object> c = asked.remove(o.optInt("id"));
          if (c != null) c.accept(o.opt("ok"));
        }

        @Override
        public void onDisconnect(WebExtension.Port p) {
          if (p == back) back = null;
        }
      };

  /** Asks parent.js; the answer is null when it could not do it. */
  void ask(String call, Consumer<Object> answer, String... args) {
    if (back == null) {
      answer.accept(null);
      return;
    }
    asked.put(++no, answer);
    try {
      JSONArray a = new JSONArray();
      for (String s : args) a.put(s);
      back.postMessage(new JSONObject().put("id", no).put("call", call).put("args", a));
    } catch (JSONException e) {
      asked.remove(no);
      answer.accept(null);
    }
  }

  /** The name that the engine itself gives to an office's jar. */
  static String jar(String id) {
    StringBuilder b = new StringBuilder("gvctx");
    boolean first = true;
    for (byte x : id.getBytes(StandardCharsets.UTF_8)) {
      b.append(first ? Integer.toHexString(x & 255) : String.format("%02x", x));
      first = false;
    }
    return b.toString();
  }

  // ------------------------------------------------------------- the rooms

  /** Takes up what the main part wrote, opens and shuts doors, and tells the engine. */
  void load() {
    JSONArray all;
    try (FileInputStream in = new FileInputStream(file(app))) {
      java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
      byte[] part = new byte[8192];
      for (int n; (n = in.read(part)) > 0; ) b.write(part, 0, n);
      all = new JSONArray(b.toString("UTF-8"));
    } catch (IOException | JSONException e) {
      all = new JSONArray();
    }
    JSONObject rules = new JSONObject();
    List<String> here = new ArrayList<>();
    for (int i = 0; i < all.length(); i++) {
      JSONObject o = all.optJSONObject(i);
      String id = o.optString("id");
      here.add(id);
      Room r = rooms.computeIfAbsent(id, Room::new);
      r.name = o.optString("name");
      r.face = o.optString("face");
      r.test = debug ? o.optString("test") : "";
      r.country = o.optString("country");
      r.zone = o.optString("zone");
      r.names = o.optJSONObject("names") == null ? new JSONObject() : o.optJSONObject("names");
      r.mail = o.optJSONObject("mail") == null ? new JSONObject() : o.optJSONObject("mail");
      r.gone = o.optJSONObject("gone") == null ? new JSONObject() : o.optJSONObject("gone");
      boolean proxy = o.optString("net").equals("proxy");
      String sealed = o.optString("proxy");
      if (r.bridge != null && (!proxy || !sealed.equals(r.sealed))) {
        r.bridge.close();
        r.bridge = null;
        r.proved = 0;
      }
      r.proxy = proxy;
      r.sealed = sealed;
      if (proxy && r.bridge == null) {
        Proxy p = Proxy.open(sealed);
        try {
          if (p != null) r.bridge = new Bridge(p);
        } catch (IOException e) {
          Log.w("Office", "door", e);
        }
      }
      try {
        // A proxy that cannot be used leaves its room without a rule: nothing gets out.
        if (proxy && r.bridge == null) continue;
        JSONObject rule = new JSONObject().put("port", proxy ? r.bridge.port() : 0).put("zone", r.zone);
        if (!r.country.isEmpty()) rule.put("lang", "en-" + r.country);
        if (!r.test.isEmpty()) rule.put("test", android.net.Uri.parse(r.test).getHost());
        rules.put(jar(id), rule);
      } catch (JSONException e) {
        Log.w("Office", "rule", e);
      }
    }
    for (String id : new ArrayList<>(rooms.keySet())) {
      if (here.contains(id)) continue;
      Room r = rooms.remove(id);
      if (r.bridge != null) r.bridge.close();
    }
    ask(
        "rules",
        x -> {
          if (x == null) return;
          started = true;
          List<Runnable> go = new ArrayList<>(waiting);
          waiting.clear();
          for (Runnable w : go) w.run();
        },
        rules.toString());
  }

  /** Before anything of an office opens: "" when its door leads where it should, else what is wrong. */
  void prove(String id, Consumer<String> done) {
    Room r = rooms.get(id);
    if (r == null) {
      done.accept("This creator has no profile");
      return;
    }
    if (!r.proxy || r.bridge != null && System.currentTimeMillis() - r.proved < PROOF && r.bridge.failed.get() < 3) {
      done.accept("");
      return;
    }
    if (r.bridge == null) {
      done.accept("The proxy cannot be used");
      return;
    }
    Bridge b = r.bridge;
    net.execute(
        () -> {
          String c;
          try {
            c = Proxy.country(b.port());
          } catch (IOException e) {
            c = "";
          }
          String got = c;
          main.post(
              () -> {
                if (got.isEmpty()) done.accept("The proxy is down");
                else if (!r.country.isEmpty() && !got.equals(r.country)) done.accept("The proxy moved to " + Proxy.name(got));
                else {
                  r.proved = System.currentTimeMillis();
                  done.accept("");
                }
              });
        });
  }

  /** The address of a site for this office; only a test room has another one. */
  String base(String id, String to) {
    Room r = rooms.get(id);
    return r == null || r.test.isEmpty() ? Sites.base(to) : r.test;
  }

  GeckoSession session(String id) {
    return new GeckoSession(
        new GeckoSessionSettings.Builder()
            .contextId(id)
            .usePrivateMode(false)
            .suspendMediaWhenInactive(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .build());
  }
}
