package com.naimat.multiface.save;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Runs the offices. It does one thing at a time and after each one looks again
 * at what matters most: a post that a member wants now, a post whose turn it
 * is, then the backup. Trouble in one place stops that place alone.
 */
final class Pilot {
  static final int DAYS = 7;
  /** A profile is looked at for new videos this often. */
  static final long FRESH = 4 * 60 * 60_000L;
  private static final long MINUTE = 60_000L;
  private static final long HOUR = 60 * MINUTE;
  private static final long ROOM = 5_000_000_000L;
  private static final String[] PLACES = {"fb", "yt"};
  private static final Map<String, String> NAME = Map.of("fb", "Facebook", "yt", "YouTube");

  private final Engine engine;
  private final Store store;
  private final Register register;
  private final Context app;
  /** What the running post says right now; only the screen needs it. */
  private String live = "";
  private long pulledAt;
  private long sweptAt;
  private long homeAt;
  private long copiedAt;
  private long wroteAt;
  private final Map<String, Long> asked = new HashMap<>();
  private int copied = -1;
  /** Accounts whose old posts are being marked; they are read first. */
  private final Set<String> wanted = new java.util.LinkedHashSet<>();
  private boolean ticking;

  Pilot(Engine engine, Context app) {
    this.engine = engine;
    this.app = app;
    store = engine.store;
    register = store.register;
    store.edit(this::upgrade);
  }

  /** From version 1.1: the same offices, and what was sent stays sent. */
  private void upgrade(JSONObject d) throws JSONException {
    JSONArray offices = Store.list(d, "offices");
    for (int i = 0; i < offices.length(); i++) {
      JSONObject o = offices.getJSONObject(i);
      if (o.has("sources")) continue;
      JSONArray s = new JSONArray();
      if (!o.optString("source").isEmpty()) s.put(o.optString("source"));
      o.put("sources", s);
      for (String k : new String[] {"source", "fbHold", "ytHold", "fbFrom", "ytFrom"}) o.remove(k);
    }
    JSONArray entries = Store.list(d, "entries");
    JSONObject sent = d.optJSONObject("sent");
    for (int i = 0; i < entries.length(); i++) {
      JSONObject e = entries.getJSONObject(i);
      if (!e.has("made")) e.put("made", Plan.posted(e.optString("post")));
      if (e.optString("ai").isEmpty() && e.optJSONArray("titles") == null) e.put("titles", new JSONArray());
      for (int n = 0; sent != null && n < offices.length(); n++) {
        for (String to : PLACES) {
          String office = offices.getJSONObject(n).optString("id");
          long at = sent.optLong(e.optString("id") + "|" + office + "|" + to);
          if (at > 0) register.put(Register.key(e.optString("post"), office, to), Register.SHARED, at);
        }
      }
    }
    d.remove("sent");
    if (d.optInt("made") < 201) {
      // Version 2.0 could take the videos of one profile for those of the next one. What it
      // fetched is not posted by itself before the right profile was read again.
      for (int i = 0; i < entries.length(); i++) {
        JSONObject e = entries.getJSONObject(i);
        if (!e.has("owner") && !e.optString("account").startsWith("phone:")) e.put("unsure", true);
      }
      engine.feed.clear();
      d.put("made", 201);
    }
    if (d.optInt("made") < 210) {
      // Videos without a caption waited for a title; now they get emojis.
      for (int i = 0; i < entries.length(); i++) if (entries.getJSONObject(i).optString("ai").equals("nocaption")) entries.getJSONObject(i).put("ai", "");
      d.put("made", 210);
    }
    JSONArray sends = Store.list(d, "sends");
    for (int i = sends.length() - 1; i >= 0; i--) if (!sends.getJSONObject(i).has("post")) sends.remove(i);
  }

  // -------------------------------------------------------------- small words

  private JSONObject d() {
    return store.live();
  }

  private static JSONArray list(JSONObject in, String name) {
    JSONArray a = in.optJSONArray(name);
    return a == null ? new JSONArray() : a;
  }

  private static List<JSONObject> all(JSONObject in, String name) {
    JSONArray a = list(in, name);
    List<JSONObject> out = new ArrayList<>(a.length());
    for (int i = 0; i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
    return out;
  }

  List<JSONObject> entries() {
    return all(d(), "entries");
  }

  private List<JSONObject> offices() {
    return all(d(), "offices");
  }

  JSONObject office(String id) {
    for (JSONObject o : offices()) if (o.optString("id").equals(id)) return o;
    return null;
  }

  private boolean on() {
    return store.setting("autopilot").equals("1");
  }

  boolean online() {
    return Poster.me == null || Poster.me.online();
  }

  private static String key(String office, String to) {
    return office + "|" + to;
  }

  private JSONObject place(String key) {
    JSONObject p = d().optJSONObject("places");
    p = p == null ? null : p.optJSONObject(key);
    return p == null ? new JSONObject() : p;
  }

  private void place(String key, Store.Edit edit) {
    store.edit(
        d -> {
          JSONObject all = Store.map(d, "places");
          edit.on(Store.map(all, key));
        });
  }

  private static boolean has(JSONObject o, String source) {
    JSONArray a = list(o, "sources");
    for (int i = 0; i < a.length(); i++) if (a.optString(i).equals(source)) return true;
    return source.equals("phone:" + o.optString("id"));
  }

  private static int per(JSONObject o, String to) {
    return o.optString(to).isEmpty() ? 0 : o.optInt(to + "Day", 2);
  }

  private long takes(String to) {
    JSONObject t = d().optJSONObject("takes");
    return t == null || t.optLong(to) <= 0 ? (to.equals("fb") ? 4 : 11) * MINUTE : t.optLong(to);
  }

  private boolean testing() {
    return Net.check;
  }

  // --------------------------------------------------------------- the line

  /** "" when it can be posted by itself, else what is missing. */
  static String missing(JSONObject e) {
    JSONArray media = e.optJSONArray("media");
    if (media == null || media.length() != 1 || !e.optBoolean("video")) return "Only single videos are posted by the app. Photos are off.";
    JSONArray t = e.optJSONArray("titles");
    if (t == null || t.optString(0).trim().isEmpty()) return "This video needs a title first. Tap the title to write one.";
    return "";
  }

  private boolean done(JSONObject o, String to, String post) {
    if (register.has(Register.key(post, o.optString("id"), to))) return true;
    long made = Plan.posted(post);
    return made > 0 && made < o.optLong("before");
  }

  private Map<String, List<JSONObject>> index = Map.of();
  private int indexed = -1;

  /** The saved videos by the account they are from. */
  private Map<String, List<JSONObject>> index() {
    if (indexed != store.version) {
      indexed = store.version;
      index = new HashMap<>();
      for (JSONObject e : entries()) index.computeIfAbsent(e.optString("account"), k -> new ArrayList<>()).add(e);
    }
    return index;
  }

  /** The videos of one place in their order: the one that is late, those moved up, then the newest. */
  private List<JSONObject> line(JSONObject o, String to) {
    List<JSONObject> out = new ArrayList<>();
    if (o.optString(to).isEmpty()) return out;
    String id = o.optString("id");
    JSONObject bad = d().optJSONObject("bad");
    JSONObject top = d().optJSONObject("top");
    List<JSONObject> own = new ArrayList<>(index().getOrDefault("phone:" + id, List.of()));
    JSONArray sources = list(o, "sources");
    for (int i = 0; i < sources.length(); i++) own.addAll(index().getOrDefault(sources.optString(i), List.of()));
    for (JSONObject e : own) {
      String post = e.optString("post");
      if (e.optBoolean("unsure") || !missing(e).isEmpty() || e.optString("ai").isEmpty() || done(o, to, post)) continue;
      if (bad != null && bad.optInt(Register.key(post, id, to)) >= 2) continue;
      out.add(e);
    }
    String front = place(key(id, to)).optString("front");
    java.util.function.ToLongFunction<JSONObject> rank =
        e -> e.optString("post").equals(front) ? Long.MAX_VALUE : top != null && top.has(e.optString("post") + "|" + id) ? Long.MAX_VALUE / 2 + top.optLong(e.optString("post") + "|" + id) : e.optLong("made") > 0 ? e.optLong("made") : e.optLong("at") / 2;
    out.sort((a, b) -> Long.compare(rank.applyAsLong(b), rank.applyAsLong(a)));
    return out;
  }

  private boolean held(JSONObject p, String to, long now) {
    if (to.equals("fb") && d().optLong("brake") > 0) return true;
    String kind = p.optString("kind");
    // A plain failure may be over by now, so it is tried again every 6 hours; a sign-in is not.
    return kind.equals("soft") ? now - p.optLong("holdAt") < 6 * HOUR : !kind.isEmpty();
  }

  /** Every place of the offices that post by themselves, with today's numbers. */
  private List<Plan.Place> places(long now) {
    long today = Plan.day(now);
    List<Plan.Place> out = new ArrayList<>();
    for (JSONObject o : offices()) {
      if (!o.optBoolean("auto") || !o.optBoolean("started")) continue;
      for (String to : PLACES) {
        int per = per(o, to);
        if (per <= 0) continue;
        String k = key(o.optString("id"), to);
        JSONObject p = place(k);
        long ago = today - p.optLong("day", today);
        if (ago != 0 || !p.has("day")) {
          int owed = Plan.owed(per, p.optInt("owed"), p.optInt("done"), ago, p.optBoolean("idle"));
          place(k, x -> x.put("day", today).put("done", 0).put("owed", owed).put("idle", false));
          p = place(k);
        }
        List<String> line = new ArrayList<>();
        for (JSONObject e : line(o, to)) line.add(e.optString("id"));
        out.add(new Plan.Place(k, line, per, p.optInt("owed"), p.optInt("done"), p.optLong("next"), held(p, to, now), takes(to)));
      }
    }
    return out;
  }

  // ------------------------------------------------------------- one more step

  /** Looks at what matters most now and starts one thing. Called again and again. */
  void tick() {
    if (ticking) return;
    ticking = true;
    try {
      step();
    } catch (JSONException | RuntimeException e) {
      android.util.Log.e("MultiFacePost", "tick", e);
    } finally {
      ticking = false;
    }
  }

  private void step() throws JSONException {
    Poster p = Poster.me;
    long now = System.currentTimeMillis();
    if (p != null && p.busy()) return;
    for (JSONObject s : p == null ? List.<JSONObject>of() : all(d(), "sends")) {
      if (s.optString("state").equals("running")) change(s.optInt("no"), x -> x.put("state", "failed").put("text", "The app was closed").put("end", now).put("quiet", true));
    }
    List<Plan.Place> places = places(now);
    boolean on = on();
    for (Plan.Place x : places) {
      boolean due = Plan.due(x, now) >= 0 && Plan.due(x, now) <= now;
      // A day without videos, or without the autopilot, is not made up for later.
      if ((!on || due && x.line.isEmpty()) && !place(x.key).optBoolean("idle")) place(x.key, y -> y.put("idle", true));
      if (on && due && !x.line.isEmpty()) {
        String post = store.entry(x.line.get(0)).optString("post");
        if (!place(x.key).optString("front").equals(post)) place(x.key, y -> y.put("front", post).put("dueAt", now));
      }
    }
    sweep(now);
    keepCopy(now);
    if (!online()) return;
    rewrite(now);
    if (p != null && p.free() && !engine.opening()) {
      JSONArray force = list(d(), "force");
      if (force.length() > 0) {
        JSONObject f = force.getJSONObject(0);
        store.edit(d -> Store.list(d, "force").remove(0));
        start(p, f.optString("entry"), f.optString("office"), f.optString("to"), false);
        return;
      }
      if (on && d().optLong("rest") < now && p.still()) {
        Plan.Place next = Plan.pick(places, now);
        if (next != null) {
          int bar = next.key.indexOf('|');
          start(p, next.line.get(0), next.key.substring(0, bar), next.key.substring(bar + 1), true);
          return;
        }
      }
    }
    pull(places, now);
  }

  /** Groq was full or away when a title was due: asked again later, one video at a time, while it is not posted yet. */
  private void rewrite(long now) {
    if (now - wroteAt < (testing() ? 5000 : 10 * MINUTE)) return;
    wroteAt = now;
    if (list(d(), "keys").length() == 0) return;
    String best = "";
    for (JSONObject e : entries()) {
      if (e.optBoolean("own") || !e.optString("ai").matches("limit|net|groq|nokey") || engine.writing(e.optString("id"))) continue;
      boolean open = false;
      for (JSONObject o : offices()) for (String to : PLACES) open |= has(o, e.optString("account")) && !o.optString(to).isEmpty() && !done(o, to, e.optString("post"));
      String id = e.optString("id");
      if (open && (best.isEmpty() || asked.getOrDefault(id, 0L) < asked.getOrDefault(best, 0L))) best = id;
    }
    if (best.isEmpty()) return;
    asked.put(best, now);
    engine.write(best);
  }

  private void start(Poster p, String entry, String office, String to, boolean auto) throws JSONException {
    JSONObject o = office(office);
    JSONObject e = store.entry(entry);
    if (o == null || e == null || o.optString(to).isEmpty() || !missing(e).isEmpty()) return;
    String title = e.getJSONArray("titles").getString(0).trim();
    List<String> tags = new ArrayList<>();
    JSONArray h = list(e, "hashtags");
    for (int i = 0; i < h.length(); i++) tags.add(h.optString(i));
    if (Captions.paid(e.optString("caption")) && !tags.contains("#ad")) tags.add(0, "#ad");
    String more = e.optString("description").trim();
    if (more.equals(title)) more = "";
    more = (more + "\n\n" + o.optString("tail").trim()).trim();
    more = (more + "\n\n" + String.join(" ", tags)).trim();
    String caption = to.equals("yt") ? more : (title + "\n\n" + more).trim();
    int[] no = {0};
    store.edit(
        d -> {
          no[0] = d.optInt("sendNo") + 1;
          d.put("sendNo", no[0]);
          JSONArray list = Store.list(d, "sends");
          list.put(
              new JSONObject().put("no", no[0]).put("entry", entry).put("post", e.optString("post")).put("title", title).put("office", office).put("to", to)
                  .put("state", "running").put("auto", auto).put("at", System.currentTimeMillis()));
          while (list.length() > 400) list.remove(0);
        });
    live = "Starting";
    p.begin(new Send(no[0], e.optString("post"), to, o.optString(to), o.optString("page"), title, caption, o.optString("kids").equals("yes"), Uri.parse(e.getJSONArray("media").getJSONObject(0).getString("uri"))));
    engine.changed();
  }

  // --------------------------------------------------------- what a post says

  private void change(int no, Store.Edit edit) {
    store.edit(d -> {
      for (JSONObject s : all(d, "sends")) if (s.optInt("no") == no) edit.on(s);
    });
    engine.changed();
  }

  private JSONObject send(int no) {
    for (JSONObject s : all(d(), "sends")) if (s.optInt("no") == no) return s;
    return new JSONObject();
  }

  void say(int no, String text) {
    live = text;
    engine.changed();
  }

  /** The last button is about to be pressed: from now on it counts as posted, come what may. */
  void pressed(int no) {
    JSONObject s = send(no);
    register.put(Register.key(s.optString("post"), s.optString("office"), s.optString("to")), Register.LOOK);
  }

  void finished(int no, String state, String text) {
    JSONObject s = send(no);
    String to = s.optString("to");
    String k = key(s.optString("office"), to);
    String mark = Register.key(s.optString("post"), s.optString("office"), to);
    long now = System.currentTimeMillis();
    boolean went = state.equals("shared") || state.equals("look");
    change(no, x -> x.put("state", went ? state : "failed").put("text", text).put("end", now));
    if (s.optString("post").isEmpty()) return;
    if (went) {
      register.put(mark, state.equals("shared") ? Register.SHARED : Register.LOOK);
      place(k, p -> {
        p.put("done", p.optInt("done") + 1).put("next", now + Plan.REST).put("fails", 0).put("front", "");
        if (state.equals("shared")) p.put("kind", "").put("hold", "");
      });
      long took = now - s.optLong("at");
      store.edit(d -> {
        Store.list(d, "log").put(new JSONArray().put(now).put(s.optString("office")).put(to).put(state));
        while (Store.list(d, "log").length() > 1500) Store.list(d, "log").remove(0);
        if (state.equals("shared")) Store.map(d, "takes").put(to, (takes(to) * 4 + took) / 5);
        d.put("row", new JSONArray());
      });
      if (Poster.me != null && state.equals("shared")) Poster.me.untell(k);
    } else if (text.startsWith("You stopped it")) {
      register.put(mark, Register.SKIP);
      place(k, p -> p.put("front", ""));
    } else if (state.equals("held") || state.equals("login")) {
      hold(k, state.equals("login") ? "login" : "page", text);
      if (state.equals("login") && to.equals("fb")) brake(now);
    } else if (text.toLowerCase(java.util.Locale.ROOT).contains("limit")) {
      // The channel's own limit for the day: not a fault, only a reason to wait.
      place(k, p -> p.put("next", Plan.tomorrow(now)));
    } else failed(k, mark, text, now);
    engine.changed();
  }

  private void failed(String k, String mark, String text, long now) {
    boolean video = text.startsWith("Not published");
    store.edit(d -> Store.map(d, "bad").put(mark, video ? 2 : Store.map(d, "bad").optInt(mark) + 1));
    boolean aside = (d().optJSONObject("bad")).optInt(mark) >= 2;
    place(k, p -> {
      p.put("next", now + 20 * MINUTE);
      if (!video) p.put("fails", p.optInt("fails") + 1);
      if (aside) p.put("front", "");
    });
    if (video) return;
    // Different places failing one after the other: the phone or the internet, not the accounts.
    store.edit(d -> {
      JSONArray row = Store.list(d, "row");
      for (int i = row.length() - 1; i >= 0; i--) if (row.optString(i).equals(k)) row.remove(i);
      row.put(k);
      if (row.length() >= 3) {
        for (int i = 0; i < row.length(); i++) Store.map(Store.map(d, "places"), row.optString(i)).put("fails", 0);
        d.put("rest", now + 30 * MINUTE).put("row", new JSONArray());
      }
    });
    if (d().optLong("rest") > now) {
      if (Poster.me != null) Poster.me.tell("rest", "3 accounts failed in a row", "It is most likely the phone or the internet. Posting rests for 30 minutes and then goes on by itself.");
    } else if (place(k).optInt("fails") >= 3 || !place(k).optString("kind").isEmpty()) hold(k, "soft", text);
  }

  private void hold(String k, String kind, String text) {
    place(k, p -> p.put("kind", kind).put("hold", text).put("holdAt", System.currentTimeMillis()).put("fails", 0));
    int bar = k.indexOf('|');
    JSONObject o = office(k.substring(0, bar));
    if (Poster.me != null && o != null) {
      Poster.me.tell(k, o.optString("name") + " on " + NAME.get(k.substring(bar + 1)) + " has stopped", text + ". Everything else goes on.");
    }
  }

  /** Several Facebook accounts ask for a sign-in within an hour: the rest is spared until a member looked. */
  private void brake(long now) {
    int n = 0;
    JSONObject places = d().optJSONObject("places");
    for (JSONObject o : offices()) {
      JSONObject p = places == null ? null : places.optJSONObject(key(o.optString("id"), "fb"));
      if (p != null && p.optString("kind").equals("login") && now - p.optLong("holdAt") < HOUR) n++;
    }
    if (n < 3) return;
    store.edit(d -> d.put("brake", now));
    if (Poster.me != null) Poster.me.tell("brake", "Facebook posting has stopped", n + " Facebook accounts asked for a sign-in within an hour. YouTube goes on. Look at them, then press Go on.");
  }

  // ------------------------------------------------------------- the backup

  void pulled() {
    pulledAt = System.currentTimeMillis();
  }

  void siteStopped(String site, String state) {
    store.edit(d -> Store.map(d, "stopped").put(site, state));
    if (Poster.me != null) {
      Poster.me.tell("site" + site, site.equals(Links.IG) ? "Instagram needs you" : "TikTok needs you", "The testing account has to sign in again. Posting goes on from the backup, but no new video comes.");
    }
  }

  private boolean closed(String source, long now) {
    String site = Feed.site(source);
    JSONObject stopped = d().optJSONObject("stopped");
    if (stopped != null && stopped.has(site)) return true;
    if (site.equals(Links.IG) && !Engine.signedIn(site)) return true;
    return store.pausedUntil(site) > now;
  }

  private void pull(List<Plan.Place> places, long now) {
    Poster p = Poster.me;
    if (engine.busy() || p != null && p.busy()) return;
    if (now - pulledAt < (testing() ? 1500 : 90_000) && wanted.isEmpty()) return;
    for (Engine.Job j : engine.jobs) if (j.state.equals("waiting")) return;
    boolean urgent = !wanted.isEmpty();
    if (!urgent) {
      if (app.getFilesDir().getUsableSpace() < ROOM && !testing()) return;
      for (Plan.Place x : places) {
        long at = Plan.due(x, now);
        if (on() && at > now && at - now < 10 * MINUTE && !x.line.isEmpty()) return;
      }
    }
    Runnable work = work(places, now);
    if (work == null) return;
    Engine.Screen s = engine.screen();
    if (s != null && s.isShowingSite()) return;
    if (s == null || !s.front()) {
      // The page is read best in front; it comes there when nobody uses the phone.
      if (p != null && p.still() && now - homeAt > 2 * MINUTE) {
        homeAt = now;
        p.home();
      }
      return;
    }
    work.run();
  }

  private Runnable work(List<Plan.Place> places, long now) {
    if (!wanted.isEmpty()) {
      String source = wanted.iterator().next();
      wanted.remove(source);
      if (!closed(source, now)) return () -> engine.feed.check(source, 5);
    }
    JSONObject best = null;
    double cover = DAYS;
    for (JSONObject o : offices()) {
      if (!o.optBoolean("auto") || !o.optBoolean("started")) continue;
      double days = cover(o, places);
      JSONArray sources = list(o, "sources");
      for (int i = 0; days >= 0 && i < sources.length(); i++) {
        String source = sources.optString(i);
        if (now - engine.feed.of(source).optLong("at") > FRESH && !closed(source, now)) {
          return () -> engine.feed.check(source, unsure(source) ? 5 : 0);
        }
      }
      if (days >= 0 && days < cover && candidate(o, now) != null) {
        best = o;
        cover = days;
      }
    }
    // A new video goes before a full backup.
    for (JSONObject o : offices()) {
      if (!o.optBoolean("auto") || !o.optBoolean("started") || cover(o, places) < 0) continue;
      String[] c = candidate(o, now);
      if (c != null && now - Plan.posted(c[1]) < 2 * 24 * HOUR) {
        best = o;
        break;
      }
    }
    if (best != null) {
      String[] c = candidate(best, now);
      return () -> engine.bring(c[0], c[1], Feed.link(c[0], c[1].substring(c[1].indexOf(':') + 1)));
    }
    // Nothing left to fetch, but the profile goes further down.
    for (JSONObject o : offices()) {
      double days = o.optBoolean("auto") && o.optBoolean("started") ? cover(o, places) : -1;
      JSONArray sources = list(o, "sources");
      for (int i = 0; days >= 0 && days < DAYS && i < sources.length(); i++) {
        String source = sources.optString(i);
        JSONObject f = engine.feed.of(source);
        if (!f.optBoolean("end") && now - f.optLong("deep") > 12 * HOUR && !closed(source, now)) {
          int rounds = Math.min(40, engine.feed.items(source).length() / 12 + 6);
          return () -> engine.feed.check(source, rounds);
        }
      }
    }
    return null;
  }

  /** For how many days the office has videos; -1 when it posts nowhere. */
  private static double cover(JSONObject o, List<Plan.Place> places) {
    double days = -1;
    for (Plan.Place p : places) {
      if (!p.key.startsWith(o.optString("id") + "|")) continue;
      double n = (double) p.line.size() / p.per;
      days = days < 0 ? n : Math.min(days, n);
    }
    return days;
  }

  /** The newest video of the office that is not here yet and still has somewhere to go. */
  private String[] candidate(JSONObject o, long now) {
    String[] best = null;
    JSONArray sources = list(o, "sources");
    for (int i = 0; i < sources.length(); i++) {
      String source = sources.optString(i);
      if (closed(source, now)) continue;
      JSONArray items = engine.feed.items(source);
      for (int n = 0; n < items.length(); n++) {
        JSONObject x = items.optJSONObject(n);
        String post = x.optString("p");
        if (x.optInt("f") >= 2 || register.has(post)) continue;
        boolean open = false;
        for (String to : PLACES) open |= per(o, to) > 0 && !done(o, to, post);
        if (!open) continue;
        if (best == null || Plan.posted(post) > Plan.posted(best[1])) best = new String[] {source, post};
        break;
      }
    }
    return best;
  }

  /** A video came in. True when it is one that the office has already, from its other account. */
  boolean arrived(JSONObject e) {
    String print = e.optString("print");
    String account = e.optString("account");
    String post = e.optString("post");
    pulled();
    boolean anywhere = false;
    boolean everywhere = true;
    for (JSONObject o : offices()) {
      if (!has(o, account)) continue;
      boolean twin = false;
      for (JSONObject x : all(d(), "prints")) {
        if (!print.isEmpty() && !x.optString("p").equals(post) && has(o, x.optString("a")) && Gallery.alike(print, x.optString("h"))) twin = true;
      }
      if (twin) for (String to : PLACES) if (!done(o, to, post)) register.put(Register.key(post, o.optString("id"), to), Register.SAME);
      anywhere = true;
      everywhere &= twin;
    }
    if (anywhere && everywhere) {
      engine.delete(e.optString("id"), true);
      return true;
    }
    if (print.isEmpty()) return false;
    store.edit(d -> {
      JSONArray all = Store.list(d, "prints");
      all.put(new JSONObject().put("p", post).put("a", account).put("h", print));
      while (all.length() > 4000) all.remove(0);
    });
    return false;
  }

  /** The account a fetched video counts for: another office's own video goes to that office. */
  String whose(String source, String owner) {
    if (source.isEmpty() || source.equals(owner)) return owner;
    for (JSONObject o : offices()) if (has(o, owner)) return owner;
    return source;
  }

  /** A profile was read: videos whose office was not certain find it, the one noted before first. */
  void confirm() {
    Set<String> sources = new java.util.LinkedHashSet<>();
    for (JSONObject o : offices()) for (int i = 0; i < list(o, "sources").length(); i++) sources.add(list(o, "sources").optString(i));
    for (JSONObject e : entries()) {
      if (!e.optBoolean("unsure")) continue;
      String post = e.optString("post");
      String was = e.optString("account");
      String now = engine.feed.has(was, post) ? was : "";
      if (now.isEmpty() && sources.contains(was) && engine.feed.of(was).optLong("at") == 0) continue;
      for (String s : sources) if (now.isEmpty() && engine.feed.has(s, post)) now = s;
      if (now.isEmpty()) continue;
      String right = now;
      store.edit(d -> {
        e.put("account", right);
        e.remove("unsure");
      });
    }
  }

  void move(String entry, String office) {
    JSONObject e = store.entry(entry);
    if (e == null || office(office) == null) return;
    store.edit(d -> {
      if (!e.has("owner") && !e.optString("account").startsWith("phone:")) e.put("owner", e.optString("account"));
      e.put("account", "phone:" + office);
      e.remove("unsure");
      JSONArray force = Store.list(d, "force");
      for (int i = force.length() - 1; i >= 0; i--) {
        JSONObject f = force.getJSONObject(i);
        if (f.optString("entry").equals(entry) && !f.optString("office").equals(office)) force.remove(i);
      }
    });
    tick();
  }

  private boolean unsure(String source) {
    for (JSONObject e : entries()) if (e.optBoolean("unsure") && e.optString("account").equals(source)) return true;
    return false;
  }

  /** The name the video was found under, for the screens. */
  private static String from(JSONObject e) {
    String s = e.optString("owner", e.optString("account"));
    return s.startsWith("phone:") ? "" : s;
  }

  void fileFailed() {
    if (Poster.me != null) Poster.me.tell("file", "A video could not be added", "It is not an MP4 video, or it could not be cleaned.");
  }

  private int keep() {
    try {
      return Math.max(testing() ? 0 : 1, Integer.parseInt(store.setting("keep")));
    } catch (NumberFormatException e) {
      return 3;
    }
  }

  /** When the file of this video goes: some days after its last place is certain; 0 if not yet. */
  private long gone(JSONObject e) {
    long last = 0;
    for (JSONObject o : offices()) {
      if (!has(o, e.optString("account"))) continue;
      for (String to : PLACES) {
        if (o.optString(to).isEmpty()) continue;
        Register.Mark m = register.get(Register.key(e.optString("post"), o.optString("id"), to));
        if (m == null || m.state().equals(Register.LOOK)) return 0;
        last = Math.max(last, m.at());
      }
    }
    return last == 0 ? 0 : last + keep() * 24 * HOUR;
  }

  private void sweep(long now) {
    if (now - sweptAt < (testing() ? 3000 : 30 * MINUTE)) return;
    sweptAt = now;
    for (JSONObject e : entries()) {
      long at = gone(e);
      if (at > 0 && at < now) engine.delete(e.optString("id"), true);
    }
    if (!on() || Poster.me == null) return;
    for (JSONObject o : offices()) {
      double days = cover(o, places(now));
      if (days >= 3) store.edit(d -> o.put("full", true));
      else if (days >= 0 && days < 2 && o.optBoolean("full")) {
        store.edit(d -> o.put("full", false));
        Poster.me.tell("stock" + o.optString("id"), o.optString("name") + " runs out of videos", "The backup is enough for less than 2 days. Add videos from the phone, or look at the testing account.");
      }
    }
  }

  // ------------------------------------------------------ a copy of the register

  JSONObject copy() throws JSONException {
    JSONObject s = new JSONObject();
    for (String k : new String[] {"language", "style", "keep", "awake"}) s.put(k, store.setting(k));
    return new JSONObject().put("multiface", 1).put("offices", list(d(), "offices")).put("accounts", list(d(), "accounts")).put("past", past()).put("settings", s).put("register", register.text());
  }

  /** Lies in Downloads, outside the app, so a new installation can take it up again. */
  private void keepCopy(long now) {
    if (copied == register.changes || now - copiedAt < HOUR) return;
    copiedAt = now;
    copied = register.changes;
    try {
      byte[] b = copy().toString().getBytes(StandardCharsets.UTF_8);
      new Thread(() -> {
        try {
          write(b);
        } catch (IOException | RuntimeException e) {
          android.util.Log.w("MultiFaceSave", "copy", e);
        }
      }).start();
    } catch (JSONException e) {
      android.util.Log.w("MultiFaceSave", "copy", e);
    }
  }

  private void write(byte[] b) throws IOException {
    android.content.SharedPreferences prefs = app.getSharedPreferences("copy", 0);
    String was = prefs.getString("uri", "");
    if (!was.isEmpty()) {
      try (OutputStream o = app.getContentResolver().openOutputStream(Uri.parse(was), "wt")) {
        o.write(b);
        return;
      } catch (IOException | RuntimeException e) {
        // Someone deleted it; a new one is made.
      }
    }
    ContentValues v = new ContentValues();
    v.put(MediaStore.MediaColumns.DISPLAY_NAME, "MultiFace-backup.json");
    v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MultiFace");
    Uri u = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
    if (u == null) throw new IOException("Downloads is not there");
    try (OutputStream o = app.getContentResolver().openOutputStream(u)) {
      o.write(b);
    }
    prefs.edit().putString("uri", u.toString()).apply();
  }

  String restore(String text) {
    try {
      JSONObject c = new JSONObject(text);
      if (!c.has("multiface")) return "This is not a MultiFace backup.";
      register.add(c.getString("register"));
      store.edit(d -> {
        Set<String> here = new HashSet<>();
        for (JSONObject o : all(d, "offices")) here.add(o.optString("id"));
        for (JSONObject o : all(c, "offices")) if (here.add(o.optString("id"))) Store.list(d, "offices").put(o);
        Set<String> known = new HashSet<>();
        JSONArray a = Store.list(d, "accounts");
        for (int i = 0; i < a.length(); i++) known.add(a.optString(i));
        JSONArray b = list(c, "accounts");
        for (int i = 0; i < b.length(); i++) if (known.add(b.optString(i))) a.put(b.optString(i));
        JSONObject old = c.optJSONObject("past");
        for (java.util.Iterator<String> i = old == null ? java.util.Collections.emptyIterator() : old.keys(); i.hasNext(); ) {
          String k = i.next();
          if (!Store.map(d, "past").has(k)) Store.map(d, "past").put(k, old.get(k));
        }
        JSONObject s = c.optJSONObject("settings");
        for (String k : new String[] {"language", "style", "keep", "awake"}) if (s != null && !s.optString(k).isEmpty()) Store.map(d, "settings").put(k, s.optString(k));
      });
      return "";
    } catch (JSONException | IOException e) {
      return "This backup could not be read.";
    }
  }

  // ------------------------------------------------------ what a member decides

  /** Keeps an office; the answer is "", "past" or what is missing. One app belongs to one office only. */
  String save(JSONObject o) throws JSONException {
    if (o.optString("name").isEmpty()) return "Write a name.";
    if (!o.optString("fb").isEmpty() && o.optString("page").isEmpty()) return "Write the Page name, exactly as Facebook writes it.";
    if (!o.optString("yt").isEmpty() && o.optString("kids").isEmpty()) return "Choose if the videos are made for kids.";
    for (JSONObject x : offices()) {
      if (x.optString("id").equals(o.optString("id"))) continue;
      for (String to : PLACES) if (!o.optString(to).isEmpty() && x.optString(to).equals(o.optString(to))) return "This app already belongs to " + x.optString("name") + ".";
    }
    JSONObject was = office(o.optString("id"));
    List<String> fresh = new ArrayList<>();
    List<String> known = new ArrayList<>();
    for (String s : strings(o, "sources")) if (was == null || !has(was, s)) (past().has(s) ? known : fresh).add(s);
    String again = o.optString("again");
    if (!known.isEmpty() && again.isEmpty()) return "past";
    o.remove("again");
    if (was == null) o.put("id", "o" + Long.toString(System.currentTimeMillis(), 36));
    else for (String k : new String[] {"before", "full"}) if (was.has(k)) o.put(k, was.get(k));
    o.put("started", fresh.isEmpty() && (was == null || was.optBoolean("started") || list(o, "sources").length() == 0));
    if (was == null && list(o, "sources").length() == 0) o.put("started", true);
    takeUp(o, was == null, known, again.equals("go"));
    List<String> left = was == null ? new ArrayList<>() : strings(was, "sources");
    left.removeAll(strings(o, "sources"));
    store.edit(d -> {
      JSONArray list = Store.list(d, "offices");
      for (int i = 0; i < list.length(); i++) {
        if (list.getJSONObject(i).optString("id").equals(o.getString("id"))) {
          list.put(i, o);
          return;
        }
      }
      list.put(o);
    });
    for (String to : PLACES) {
      // Another app in this place: its trouble went with the old one, its line stays.
      if (was != null && !was.optString(to).equals(o.optString(to))) release(o.optString("id"), to);
    }
    if (!left.isEmpty()) clear(was, left);
    return "";
  }

  private static List<String> strings(JSONObject in, String name) {
    List<String> out = new ArrayList<>();
    JSONArray a = list(in, name);
    for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
    return out;
  }

  // ------------------------------------------- profiles that were here before

  /** What was posted from a profile that was removed: by profile, its posts and where they went. */
  private JSONObject past() {
    JSONObject p = d().optJSONObject("past");
    return p == null ? new JSONObject() : p;
  }

  /** The profiles of this office that were here before, with how much was posted from them. */
  JSONArray known(JSONObject o) throws JSONException {
    JSONArray out = new JSONArray();
    JSONObject was = office(o.optString("id"));
    for (String s : strings(o, "sources")) {
      JSONObject p = past().optJSONObject(s);
      if (p == null || was != null && has(was, s)) continue;
      int[] n = new int[2];
      JSONArray marks = list(p, "marks");
      for (int i = 0; i < marks.length(); i++) {
        JSONArray m = marks.getJSONArray(i);
        if (m.getString(2).matches("shared|look")) n[m.getString(1).equals("fb") ? 0 : 1]++;
      }
      out.put(new JSONObject().put("source", s).put("fb", n[0]).put("yt", n[1]));
    }
    return out;
  }

  /** A profile is back: it goes on where it was, or everything of it counts as not posted. */
  private void takeUp(JSONObject o, boolean fresh, List<String> known, boolean goOn) throws JSONException {
    Map<String, Register.Mark> marks = new HashMap<>();
    for (String s : known) {
      JSONObject p = past().getJSONObject(s);
      if (goOn && fresh) o.put("before", Math.max(o.optLong("before"), p.optLong("before")));
      JSONArray a = list(p, "marks");
      for (int i = 0; i < a.length(); i++) {
        JSONArray m = a.getJSONArray(i);
        String k = Register.key(m.getString(0), o.getString("id"), m.getString(1));
        if (goOn && !register.has(k)) marks.put(k, new Register.Mark(m.getString(2), fresh ? m.getLong(3) : System.currentTimeMillis()));
        if (!goOn && register.has(k)) marks.put(k, new Register.Mark(Register.OPEN, System.currentTimeMillis()));
      }
    }
    if (!goOn && known.size() == list(o, "sources").length()) o.remove("before");
    register.putAll(marks);
    store.edit(d -> {
      for (String s : known) Store.map(d, "past").remove(s);
    });
  }

  /** Everything of these profiles leaves the phone, unless another office has them; what was posted is noted. */
  private void clear(JSONObject o, List<String> sources) throws JSONException {
    String id = o.optString("id");
    boolean whole = office(id) == null;
    Map<String, Map<String, Register.Mark>> did = register.of(id);
    Map<String, Set<String>> posts = new HashMap<>();
    Set<String> sure = new HashSet<>();
    for (String s : strings(o, "sources")) {
      Set<String> own = new HashSet<>();
      for (JSONObject x : all(engine.feed.of(s), "items")) own.add(x.optString("p"));
      for (JSONObject e : entries()) if (e.optString("account").equals(s)) own.add(e.optString("post"));
      for (JSONObject x : all(d(), "prints")) if (x.optString("a").equals(s)) own.add(x.optString("p"));
      posts.put(s, own);
      sure.addAll(own);
    }
    store.edit(d -> {
      JSONObject past = Store.map(d, "past");
      for (String s : sources) {
        JSONObject p = Store.map(past, s);
        JSONArray marks = Store.list(p, "marks");
        Set<String> noted = new HashSet<>();
        for (int i = 0; i < marks.length(); i++) noted.add(marks.getJSONArray(i).getString(0) + "|" + marks.getJSONArray(i).getString(1));
        for (String post : did.keySet()) {
          // A post whose profile is not known any more counts for each one of that site.
          if (!posts.get(s).contains(post) && (sure.contains(post) || !post.startsWith(Feed.site(s) + ":"))) continue;
          for (String to : did.get(post).keySet()) {
            Register.Mark m = did.get(post).get(to);
            if (noted.add(post + "|" + to)) marks.put(new JSONArray().put(post).put(to).put(m.state()).put(m.at()));
          }
        }
        p.put("before", Math.max(p.optLong("before"), o.optLong("before")));
        boolean any = p.optLong("before") > 0;
        for (int i = 0; i < marks.length(); i++) any |= !marks.getJSONArray(i).getString(2).equals(Register.SAME);
        if (!any) past.remove(s);
      }
    });

    Set<String> gone = new HashSet<>();
    for (String s : sources) {
      boolean used = false;
      for (JSONObject x : offices()) used |= has(x, s);
      if (!used) gone.add(s);
    }
    if (whole) gone.add("phone:" + id);
    List<JSONObject> videos = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (JSONObject e : entries()) {
      if (!gone.contains(e.optString("account"))) continue;
      videos.add(e);
      ids.add(e.optString("id"));
    }
    for (JSONObject s : all(d(), "sends")) {
      if (!s.optString("state").equals("running") || !(whole && s.optString("office").equals(id)) && !ids.contains(s.optString("entry"))) continue;
      String mark = Register.key(s.optString("post"), s.optString("office"), s.optString("to"));
      boolean open = !register.has(mark);
      if (Poster.me != null) Poster.me.stop();
      if (open && register.has(mark)) register.put(mark, Register.OPEN);
    }
    Map<String, Register.Mark> free = new HashMap<>();
    for (String s : gone) {
      engine.dropFrom(s);
      wanted.remove(s);
      if (!s.startsWith("phone:")) engine.feed.forget(s);
      for (String post : posts.getOrDefault(s, Set.of())) if (register.has(post)) free.put(post, new Register.Mark(Register.OPEN, System.currentTimeMillis()));
    }
    // A post that is fetched once more later must not count as downloaded already.
    for (String post : whole ? did.keySet() : Set.<String>of()) {
      if (register.has(post) && !sure.contains(post) && gone.containsAll(sources)) free.put(post, new Register.Mark(Register.OPEN, System.currentTimeMillis()));
    }
    register.putAll(free);
    engine.deleteAll(videos);
    store.edit(d -> {
      JSONArray force = Store.list(d, "force");
      for (int i = force.length() - 1; i >= 0; i--) {
        JSONObject f = force.getJSONObject(i);
        if (whole && f.optString("office").equals(id) || ids.contains(f.optString("entry"))) force.remove(i);
      }
      JSONArray prints = Store.list(d, "prints");
      for (int i = prints.length() - 1; i >= 0; i--) if (gone.contains(prints.getJSONObject(i).optString("a"))) prints.remove(i);
      JSONArray accounts = Store.list(d, "accounts");
      for (int i = accounts.length() - 1; i >= 0; i--) if (gone.contains(accounts.optString(i))) accounts.remove(i);
      if (!whole) return;
      for (String k : new String[] {"places", "bad", "top"}) {
        JSONObject m = Store.map(d, k);
        for (java.util.Iterator<String> i = m.keys(); i.hasNext(); ) if (("|" + i.next() + "|").contains("|" + id + "|")) i.remove();
      }
      JSONArray sends = Store.list(d, "sends");
      for (int i = sends.length() - 1; i >= 0; i--) if (sends.getJSONObject(i).optString("office").equals(id)) sends.remove(i);
      JSONArray log = Store.list(d, "log");
      for (int i = log.length() - 1; i >= 0; i--) if (log.getJSONArray(i).optString(1).equals(id)) log.remove(i);
      JSONArray row = Store.list(d, "row");
      for (int i = row.length() - 1; i >= 0; i--) if (row.optString(i).startsWith(id + "|")) row.remove(i);
    });
    if (whole && Poster.me != null) for (String t : new String[] {key(id, "fb"), key(id, "yt"), "stock" + id}) Poster.me.untell(t);
  }

  void own(String source) {
    if (!store.hasAccount(source)) store.edit(d -> Store.list(d, "accounts").put(source));
  }

  void dropOffice(String id) throws JSONException {
    JSONObject o = office(id);
    if (o == null) return;
    store.edit(d -> {
      JSONArray list = Store.list(d, "offices");
      for (int i = list.length() - 1; i >= 0; i--) if (list.getJSONObject(i).optString("id").equals(id)) list.remove(i);
    });
    clear(o, strings(o, "sources"));
  }

  /** The member wants to mark the old posts: the profile is read next. */
  void want(String source) {
    if (engine.feed.items(source).length() == 0 || System.currentTimeMillis() - engine.feed.of(source).optLong("deep") > HOUR) wanted.add(source);
    tick();
  }

  /** What was posted before the app came: all before a day, and single ones. */
  void old(String id, JSONArray posts, long before) {
    JSONObject o = office(id);
    if (o == null) return;
    Set<String> old = new HashSet<>();
    for (int i = 0; i < posts.length(); i++) old.add(posts.optString(i));
    for (String to : PLACES) {
      for (String post : old) if (!register.has(Register.key(post, id, to))) register.put(Register.key(post, id, to), Register.OLD);
      JSONArray sources = list(o, "sources");
      for (int i = 0; i < sources.length(); i++) {
        for (JSONObject x : all(engine.feed.of(sources.optString(i)), "items")) {
          Register.Mark m = register.get(Register.key(x.optString("p"), id, to));
          if (m != null && m.state().equals(Register.OLD) && !old.contains(x.optString("p"))) register.put(Register.key(x.optString("p"), id, to), Register.OPEN);
        }
      }
    }
    store.edit(d -> o.put("started", true).put("before", before));
    pulledAt = 0;
    tick();
  }

  /** Post now, or take that back. "again" when it was there before. */
  String force(String entry, String office, String to, boolean again) throws JSONException {
    JSONObject o = office(office);
    JSONObject e = store.entry(entry);
    if (o == null || e == null || o.optString(to).isEmpty()) return "Choose the app of this office first.";
    if (!missing(e).isEmpty()) return missing(e);
    JSONArray force = list(d(), "force");
    for (int i = 0; i < force.length(); i++) {
      JSONObject f = force.getJSONObject(i);
      if (f.optString("entry").equals(entry) && f.optString("office").equals(office) && f.optString("to").equals(to)) {
        int at = i;
        store.edit(d -> Store.list(d, "force").remove(at));
        return "back";
      }
    }
    if (Poster.me != null && Poster.me.busy()) {
      for (JSONObject s : all(d(), "sends")) {
        if (s.optString("state").equals("running") && s.optString("entry").equals(entry) && s.optString("office").equals(office) && s.optString("to").equals(to)) return "It is being posted right now.";
      }
    }
    String mark = Register.key(e.optString("post"), office, to);
    if (register.has(mark) && !again) return "again";
    store.edit(d -> {
      Store.list(d, "force").put(new JSONObject().put("entry", entry).put("office", office).put("to", to));
      Store.map(d, "bad").remove(mark);
    });
    tick();
    return "";
  }

  void top(String entry, String office) {
    JSONObject e = store.entry(entry);
    if (e == null) return;
    store.edit(d -> Store.map(d, "top").put(e.optString("post") + "|" + office, System.currentTimeMillis() / 1000));
    for (String to : PLACES) place(key(office, to), p -> p.put("front", ""));
  }

  /** skip, old (the team posted it) or open, for all places of the office. */
  void mark(String post, String office, String state) {
    for (String to : PLACES) {
      Register.Mark m = register.get(Register.key(post, office, to));
      boolean mine = m == null || m.state().equals(Register.SKIP) || m.state().equals(Register.OLD);
      if (mine) register.put(Register.key(post, office, to), state);
      store.edit(d -> Store.map(d, "bad").remove(Register.key(post, office, to)));
    }
  }

  /** The answer to "did this one go out?". */
  void look(int no, boolean yes) {
    JSONObject s = send(no);
    String mark = Register.key(s.optString("post"), s.optString("office"), s.optString("to"));
    register.put(mark, yes ? Register.SHARED : Register.OPEN);
    change(no, x -> x.put("state", yes ? "shared" : "failed").put("text", yes ? "" : "It was not there").put("quiet", true));
    if (!yes) place(key(s.optString("office"), s.optString("to")), p -> p.put("front", s.optString("post")).put("done", Math.max(0, p.optInt("done") - 1)));
    tick();
  }

  void release(String office, String to) {
    place(key(office, to), p -> p.put("kind", "").put("hold", "").put("fails", 0).put("next", 0));
    if (Poster.me != null) Poster.me.untell(key(office, to));
  }

  void releaseAll() {
    store.edit(d -> d.put("brake", 0));
    for (JSONObject o : offices()) if (place(key(o.optString("id"), "fb")).optString("kind").equals("login")) release(o.optString("id"), "fb");
    if (Poster.me != null) Poster.me.untell("brake");
  }

  void opened(String entry, String office) {
    JSONObject e = store.entry(entry);
    if (e != null) register.put(Register.key(e.optString("post"), office, "yt"), Register.OLD);
  }

  // ------------------------------------------------------------- the screens

  JSONArray cards() throws JSONException {
    JSONArray out = new JSONArray();
    for (JSONObject e : entries()) {
      if (out.length() >= 400) break;
      out.put(new JSONObject().put("id", e.optString("id")).put("title", list(e, "titles").optString(0)).put("thumb", e.optBoolean("thumb")).put("video", e.optBoolean("video"))
          .put("n", list(e, "media").length()).put("at", e.optLong("at")).put("ai", e.optString("ai")).put("from", from(e)));
    }
    return out;
  }

  /** One video with all its words and where it stands. */
  JSONObject detail(String id) throws JSONException {
    JSONObject e = store.entry(id);
    if (e == null) return null;
    JSONObject v = new JSONObject(e.toString()).put("writing", engine.writing(id)).put("missing", missing(e)).put("gone", gone(e)).put("from", from(e));
    JSONArray places = new JSONArray();
    Map<String, Long> when = new HashMap<>();
    for (Plan.Slot s : slots(System.currentTimeMillis(), 600)) if (s.video().equals(id)) when.putIfAbsent(s.key(), s.at());
    JSONObject bad = d().optJSONObject("bad");
    for (JSONObject o : offices()) {
      for (String to : PLACES) {
        if (o.optString(to).isEmpty()) continue;
        String k = key(o.optString("id"), to);
        String mark = Register.key(e.optString("post"), o.optString("id"), to);
        Register.Mark m = register.get(mark);
        boolean forced = false;
        for (JSONObject f : all(d(), "force")) forced |= f.optString("entry").equals(id) && key(f.optString("office"), f.optString("to")).equals(k);
        places.put(new JSONObject().put("office", o.optString("id")).put("name", o.optString("name")).put("to", to).put("own", has(o, e.optString("account")))
            .put("state", m == null ? "" : m.state()).put("at", m == null ? 0 : m.at()).put("when", when.getOrDefault(k, 0L)).put("forced", forced)
            .put("bad", bad != null && bad.optInt(mark) >= 2));
      }
    }
    return v.put("places", places);
  }

  private List<Plan.Slot> slots(long now, int max) {
    List<Plan.Place> places = places(now);
    if (!on()) return List.of();
    long from = now;
    for (JSONObject s : all(d(), "sends")) if (s.optString("state").equals("running")) from = Math.max(from, s.optLong("at") + takes(s.optString("to")));
    return Plan.forecast(places, Math.max(from, d().optLong("rest")), max);
  }

  /** The profile for the page that marks old posts. */
  JSONObject profile(String id) throws JSONException {
    JSONObject o = office(id);
    JSONArray posts = new JSONArray();
    String error = "";
    boolean reading = false;
    boolean read = true;
    JSONArray sources = list(o == null ? new JSONObject() : o, "sources");
    for (int i = 0; i < sources.length(); i++) {
      String source = sources.optString(i);
      JSONObject f = engine.feed.of(source);
      boolean busy = wanted.contains(source) || engine.feed.now().equals(source);
      reading |= busy;
      if (!busy && f.optLong("deep") == 0) read = false;
      if (!busy && !f.optString("error").isEmpty()) error = f.optString("error");
      if (closed(source, System.currentTimeMillis())) error = "login";
      if (store.pausedUntil(Feed.site(source)) > System.currentTimeMillis()) error = "pause";
      for (JSONObject x : all(f, "items")) {
        String post = x.optString("p");
        boolean old = false;
        for (String to : PLACES) old |= register.has(Register.key(post, id, to));
        posts.put(new JSONObject().put("p", post).put("at", Plan.posted(post)).put("old", old));
      }
    }
    return new JSONObject().put("office", id).put("posts", posts).put("reading", reading).put("read", read).put("error", error).put("before", o == null ? 0 : o.optLong("before"));
  }

  /** The picture of a post on a profile, for the page above. */
  String picture(String post) {
    for (JSONObject o : offices()) {
      JSONArray sources = list(o, "sources");
      for (int i = 0; i < sources.length(); i++) for (JSONObject x : all(engine.feed.of(sources.optString(i)), "items")) if (x.optString("p").equals(post)) return x.optString("i");
    }
    return "";
  }

  void view(JSONObject v) throws JSONException {
    long now = System.currentTimeMillis();
    JSONObject d = d();
    List<Plan.Place> places = places(now);
    Map<String, Plan.Place> of = new HashMap<>();
    for (Plan.Place p : places) of.put(p.key, p);
    int planFb = 0;
    int planYt = 0;
    double load = 0;
    JSONArray offices = new JSONArray();
    for (JSONObject o : offices()) {
      JSONObject x = new JSONObject(o.toString());
      for (String to : PLACES) {
        if (o.optString(to).isEmpty()) continue;
        String k = key(o.optString("id"), to);
        JSONObject p = place(k);
        Plan.Place q = of.get(k);
        int per = per(o, to);
        long due = q == null ? -1 : Plan.due(q, now);
        x.put(to + "Now", new JSONObject().put("done", p.optInt("done")).put("owed", p.optInt("owed")).put("hold", p.optString("hold")).put("kind", p.optString("kind"))
            .put("left", q == null ? line(o, to).size() : q.line.size()).put("next", due));
        if (q == null) continue;
        if (to.equals("fb")) planFb += per;
        else planYt += per;
        load += per * takes(to);
      }
      double days = cover(o, places);
      offices.put(x.put("days", days < 0 ? 0 : Math.min(DAYS, days)));
    }
    v.put("offices", offices);

    // The line: one row for each video and office, with its two times.
    Map<String, JSONObject> rows = new java.util.LinkedHashMap<>();
    for (JSONObject f : all(d, "force")) row(rows, f.optString("entry"), key(f.optString("office"), f.optString("to")), 0, "Wanted now");
    for (Plan.Slot s : slots(now, 240)) row(rows, s.video(), s.key(), s.at(), "");
    JSONArray line = new JSONArray();
    for (JSONObject r : rows.values()) if (line.length() < 80) line.put(r);
    v.put("line", line);

    JSONArray done = new JSONArray();
    List<JSONObject> sends = all(d, "sends");
    JSONObject running = null;
    for (int i = sends.size() - 1; i >= 0; i--) {
      JSONObject s = sends.get(i);
      if (s.optString("state").equals("running")) running = s;
      else if (!s.optBoolean("quiet") || s.optString("state").equals("shared")) {
        if (done.length() < 100) done.put(s);
      }
    }
    v.put("done", done);
    v.put("now", running == null ? JSONObject.NULL : new JSONObject(running.toString()).put("text", live));
    v.put("reading", engine.feed.now());
    v.put("importing", engine.waiting());

    JSONArray aside = new JSONArray();
    JSONObject bad = d.optJSONObject("bad");
    for (JSONObject e : entries()) {
      for (JSONObject o : offices()) {
        if (!has(o, e.optString("account"))) continue;
        boolean open = false;
        boolean broke = false;
        for (String to : PLACES) {
          if (o.optString(to).isEmpty() || done(o, to, e.optString("post"))) continue;
          open = true;
          broke |= bad != null && bad.optInt(Register.key(e.optString("post"), o.optString("id"), to)) >= 2;
        }
        String why = !open ? "" : e.optBoolean("unsure") ? "Its office is checked again" : broke ? "It failed twice" : missing(e).contains("title") && !e.optString("ai").isEmpty() ? "Needs a title" : "";
        if (!why.isEmpty() && aside.length() < 50) aside.put(new JSONObject().put("id", e.optString("id")).put("office", o.optString("id")).put("why", why));
      }
    }
    v.put("aside", aside);

    long today = Plan.day(now);
    int[][] n = new int[3][2];
    JSONArray log = list(d, "log");
    for (int i = log.length() - 1; i >= 0; i--) {
      JSONArray l = log.optJSONArray(i);
      long ago = today - Plan.day(l.optLong(0));
      if (ago > 7) break;
      int to = l.optString(2).equals("fb") ? 0 : 1;
      if (ago == 0) n[0][to]++;
      if (ago == 1) n[1][to]++;
      if (ago < 7) n[2][to]++;
    }
    JSONArray stats = new JSONArray();
    for (int[] x : n) stats.put(new JSONArray().put(x[0]).put(x[1]));
    v.put("stats", stats).put("plan", new JSONArray().put(planFb).put(planYt));
    v.put("load", Math.round(load / (24 * HOUR * 0.75) * 100));
    v.put("auto", on()).put("helper", Poster.me != null).put("paused", app.getSharedPreferences("auto", 0).getBoolean("paused", false));
    v.put("online", online()).put("brake", d.optLong("brake") > 0).put("rest", d.optLong("rest") > now ? d.optLong("rest") : 0);
    v.put("stopped", Store.map(d, "stopped"));
    long bytes = 0;
    for (JSONObject e : entries()) bytes += e.optLong("bytes");
    v.put("space", new JSONArray().put(bytes).put(app.getFilesDir().getUsableSpace()));
  }

  private void row(Map<String, JSONObject> rows, String entry, String key, long at, String why) throws JSONException {
    int bar = key.indexOf('|');
    String office = key.substring(0, bar);
    JSONObject e = store.entry(entry);
    if (e == null) return;
    JSONObject r = rows.get(entry + "|" + office);
    if (r == null) {
      JSONObject p = place(key);
      boolean late = p.optString("front").equals(e.optString("post")) && System.currentTimeMillis() - p.optLong("dueAt") > 10 * MINUTE;
      String kind = !why.isEmpty() ? why : late ? "Missed" : System.currentTimeMillis() - e.optLong("made") < 3 * 24 * HOUR ? "New" : "Backup";
      r = new JSONObject().put("id", entry).put("office", office).put("why", kind);
      rows.put(entry + "|" + office, r);
    }
    r.put(key.substring(bar + 1), at);
  }
}
