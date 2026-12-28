package com.naimat.multiface.save;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Which videos stand on the offices' own profiles: read from the profile page
 * itself, one page at a time, and kept so that it is not read more than needed.
 */
final class Feed {
  private static final long SLOW = 90_000;
  private final Engine engine;
  private final AtomicFile file;
  private final File faces;
  private final java.util.concurrent.ExecutorService work = java.util.concurrent.Executors.newSingleThreadExecutor();
  private final Handler main = new Handler(Looper.getMainLooper());
  private JSONObject data;
  private String reading = "";
  private int rounds;
  private String tester = "";
  private long started;
  private boolean loaded;
  private String script;

  Feed(Engine engine, Context c) {
    this.engine = engine;
    file = new AtomicFile(new File(c.getFilesDir(), "feed.json"));
    faces = new File(c.getFilesDir(), "faces");
    faces.mkdirs();
    try {
      data = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
    } catch (Exception e) {
      data = new JSONObject();
    }
  }

  static String site(String source) {
    return source.substring(0, source.indexOf(':'));
  }

  static String link(String source, String code) {
    return source.startsWith(Links.TT)
        ? "https://www.tiktok.com/@" + source.substring(source.indexOf(':') + 1) + "/video/" + code
        : "https://www.instagram.com/p/" + code + "/";
  }

  /** What was read before is thrown away, so every profile is read anew. */
  void clear() {
    data = new JSONObject();
    save();
  }

  /** Nobody posts from this profile any more. */
  void forget(String source) {
    if (reading.equals(source)) {
      reading = "";
      engine.next();
    }
    face(source).delete();
    if (data.remove(source) != null) save();
  }

  boolean has(String source, String post) {
    JSONArray a = items(source);
    for (int i = 0; i < a.length(); i++) if (a.optJSONObject(i).optString("p").equals(post)) return true;
    return false;
  }

  boolean reading() {
    return !reading.isEmpty();
  }

  String now() {
    return reading;
  }

  JSONObject of(String source) {
    JSONObject f = data.optJSONObject(source);
    return f == null ? new JSONObject() : f;
  }

  /** The posts of a profile, newest first: p the post, i its picture, f failures. */
  JSONArray items(String source) {
    JSONArray a = of(source).optJSONArray("items");
    return a == null ? new JSONArray() : a;
  }

  private void save() {
    try {
      FileOutputStream o = file.startWrite();
      try {
        o.write(data.toString().getBytes(StandardCharsets.UTF_8));
        file.finishWrite(o);
      } catch (Exception e) {
        file.failWrite(o);
      }
    } catch (Exception e) {
      android.util.Log.w("MultiFaceSave", "feed", e);
    }
  }

  /** The small picture of a profile, kept in the app. */
  File face(String source) {
    return new File(faces, source.replaceAll("[^\\w.-]", "_") + ".jpg");
  }

  /** Each profile with its name and what is known about its videos, for the screens. */
  JSONObject people() throws JSONException {
    JSONObject all = new JSONObject();
    for (java.util.Iterator<String> i = data.keys(); i.hasNext(); ) {
      String s = i.next();
      JSONObject f = of(s);
      JSONArray items = items(s);
      all.put(s, new JSONObject().put("name", f.optString("name")).put("n", items.length()).put("at", f.optLong("at")).put("error", f.optString("error")).put("face", face(s).exists() ? face(s).lastModified() : 0)
          .put("newest", items.length() == 0 ? 0 : Plan.posted(items.getJSONObject(0).optString("p"))));
    }
    return all;
  }

  /** Name and picture stand on the page that was read anyway; the picture is fetched anew once a week. */
  private void meet(String source, JSONObject v, JSONObject f) throws JSONException {
    if (!v.optString("name").isBlank()) f.put("name", v.optString("name").trim());
    String url = v.optString("face");
    File to = face(source);
    if (!url.startsWith("http") || to.exists() && System.currentTimeMillis() - to.lastModified() < 7 * Plan.DAY) return;
    work.execute(() -> {
      File part = new File(faces, to.getName() + ".part");
      part.delete();
      try {
        Net.download(site(source), url, engine.agent, "", part, (a, b) -> {});
        android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeFile(part.getPath());
        if (b == null) return;
        int n = Math.min(b.getWidth(), b.getHeight());
        android.graphics.Bitmap c = android.graphics.Bitmap.createScaledBitmap(android.graphics.Bitmap.createBitmap(b, (b.getWidth() - n) / 2, (b.getHeight() - n) / 2, n, n), 192, 192, true);
        try (FileOutputStream o = new FileOutputStream(to)) {
          c.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, o);
        }
        main.post(engine::changed);
      } catch (java.io.IOException e) {
        android.util.Log.w("MultiFaceSave", "face", e);
      } finally {
        part.delete();
      }
    });
  }

  void check(String source, int rounds) {
    Engine.Page s = engine.page();
    if (reading() || s == null) return;
    reading = source;
    this.rounds = rounds;
    started = System.currentTimeMillis();
    loaded = false;
    tester = engine.testers.reader(source);
    s.as(tester);
    String user = source.substring(source.indexOf(':') + 1);
    s.open(Net.base(site(source)) + (source.startsWith(Links.TT) ? "/@" + user : "/" + user + "/reels/"));
    main.postDelayed(this::look, 1200);
    engine.changed();
  }

  void loaded() {
    loaded = true;
  }

  private void look() {
    Engine.Page s = engine.page();
    if (!reading()) return;
    if (s == null || engine.showingSite()) {
      done("");
      return;
    }
    if (System.currentTimeMillis() - started > SLOW + rounds * 4000L) {
      done("slow");
      return;
    }
    if (script == null) script = engine.asset("feed.js");
    String site = site(reading);
    s.ask(
        script.replace("$SITE", site).replace("$USER", reading.substring(site.length() + 1)).replace("$SIGNED", String.valueOf(Engine.signedIn(site, tester)))
            .replace("$READY", String.valueOf(loaded)).replace("$ROUNDS", String.valueOf(rounds)),
        this::answer);
  }

  private void answer(String raw) {
    if (!reading()) return;
    JSONObject v = null;
    try {
      Object text = new JSONTokener(raw == null ? "null" : raw).nextValue();
      if (text instanceof String t) v = new JSONObject(t);
    } catch (JSONException e) {
      // Between two addresses; it is asked again.
    }
    String s = v == null ? "wait" : v.optString("s");
    if (s.equals("wait")) main.postDelayed(this::look, 700);
    else if (s.equals("feed")) {
      take(v);
      done("");
    } else done(s);
  }

  private void take(JSONObject v) {
    try {
      JSONObject f = of(reading);
      String site = site(reading);
      java.util.Map<String, JSONObject> all = new java.util.HashMap<>();
      JSONArray old = items(reading);
      for (int i = 0; i < old.length(); i++) all.put(old.getJSONObject(i).getString("p"), old.getJSONObject(i));
      JSONArray got = v.getJSONArray("items");
      for (int i = 0; i < got.length(); i++) {
        JSONObject g = got.getJSONObject(i);
        String post = site + ":" + g.getString("code");
        JSONObject x = all.computeIfAbsent(post, k -> new JSONObject());
        x.put("p", post).put("i", g.optString("pic"));
      }
      java.util.List<JSONObject> list = new java.util.ArrayList<>(all.values());
      list.sort((a, b) -> Long.compare(Plan.posted(b.optString("p")), Plan.posted(a.optString("p"))));
      f.put("items", new JSONArray(list)).put("at", System.currentTimeMillis()).put("error", "");
      if (rounds > 0) f.put("deep", System.currentTimeMillis());
      if (v.optBoolean("end")) f.put("end", true);
      meet(reading, v, f);
      data.put(reading, f);
      save();
      engine.pilot.confirm();
    } catch (JSONException e) {
      android.util.Log.w("MultiFaceSave", "feed", e);
    }
  }

  private void done(String error) {
    String source = reading;
    reading = "";
    if (!error.isEmpty()) {
      try {
        // Tried again in 30 minutes, not at once.
        data.put(source, of(source).put("error", error).put("at", System.currentTimeMillis() - Pilot.FRESH + 30 * 60_000L));
      } catch (JSONException e) {
        // Plain words always go in.
      }
      save();
      stop(source, tester, error);
    }
    engine.pilot.pulled();
    if (engine.page() != null) engine.page().rest();
    engine.next();
  }

  /** A sign-in or a check needs a hand; nothing is asked of that site before. */
  private void stop(String source, String tester, String state) {
    if (state.equals("login") || state.equals("check")) engine.pilot.siteStopped(site(source), tester, state);
  }

  /** A video for the backup that did not come. */
  void failed(String source, String tester, String post, String state, String error) {
    stop(source, tester, state);
    if (state.equals("failed")) {
      boolean hopeless = error.equals("photo") || error.equals("gone");
      boolean site = error.equals("refused") || error.startsWith("pause") || !engine.pilot.online();
      JSONArray a = items(source);
      try {
        for (int i = 0; i < a.length(); i++) {
          JSONObject x = a.getJSONObject(i);
          if (x.optString("p").equals(post) && !site) x.put("f", hopeless ? 9 : x.optInt("f") + 1);
        }
      } catch (JSONException e) {
        // A number always goes in.
      }
      save();
    }
    engine.pilot.pulled();
  }
}
