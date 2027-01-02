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
  /** The profile of the office whose turn is near is looked at once more, but not oftener than this. */
  private static final long SOON = 60 * MINUTE;
  /** A video this young goes before all others. */
  private static final long NEW = 2 * 24 * HOUR;
  static final String[] PLACES = {"fb", "yt", "tt"};
  static final Map<String, String> NAME = Map.of("fb", "Facebook", "yt", "YouTube", "tt", "TikTok");

  final Engine engine;
  private final Store store;
  private final Register register;
  final Context app;
  /** What the running post says right now; only the screen needs it. */
  private String live = "";
  private long pulledAt;
  private long sweptAt;
  private long copiedAt;
  private long wroteAt;
  private final Map<String, Long> asked = new HashMap<>();
  private int copied = -1;
  /** Accounts whose old posts are being marked; they are read first. */
  private final Set<String> wanted = new java.util.LinkedHashSet<>();
  private boolean ticking;
  final Studios studios;
  final Rounds rounds;
  final Errands errands;
  final Twins twins;
  final Posts posts;
  final Talk talk;
  /** Offices whose Facebook app is opened next, only to read the name of its Page. */
  private final Set<String> tests = new java.util.LinkedHashSet<>();
  private String why = "";
  final Wire wire;
  final Sheet sheet;
  final Gram gram;

  Store store() {
    return store;
  }

  Pilot(Engine engine, Context app) {
    this.engine = engine;
    this.app = app;
    store = engine.store;
    register = store.register;
    studios = new Studios(app, this::heard);
    rounds = new Rounds(this, store, app);
    errands = new Errands(this);
    twins = new Twins(this);
    posts = new Posts(this, store);
    wire = new Wire(app);
    sheet = new Sheet(this, wire);
    gram = new Gram(this, wire);
    talk = new Talk(this, store, app);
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
    if (d.optInt("made") < 220) {
      // From here on the day is shared by all posts; before, each place had its own rest of 3 hours.
      JSONObject places = Store.map(d, "places");
      for (java.util.Iterator<String> i = places.keys(); i.hasNext(); ) {
        JSONObject p = places.getJSONObject(i.next());
        long last = p.optLong("next") > 0 ? p.optLong("next") - 3 * HOUR : 0;
        p.put("last", Math.min(last, System.currentTimeMillis())).put("next", last > 0 ? last + Plan.DAY : 0);
        for (String k : new String[] {"day", "done", "owed", "idle", "front", "dueAt"}) p.remove(k);
      }
      d.put("made", 220);
    }
    JSONArray sends = Store.list(d, "sends");
    for (int i = sends.length() - 1; i >= 0; i--) if (!sends.getJSONObject(i).has("post")) sends.remove(i);
    if (d.optInt("made") < 320) {
      // Before, the word of a site was believed. The posts of the last days are looked for anew, and
      // only what is public counts; what was held back because of a claim gets another try.
      long now = System.currentTimeMillis();
      JSONArray posts = Store.list(d, "posts");
      for (int i = 0; i < posts.length(); i++) {
        JSONObject p = posts.getJSONObject(i);
        if (p.has("stand") || p.optString("office").isEmpty()) continue;
        boolean old = now - p.optLong("at") > 3 * Plan.DAY;
        p.put("stand", !old ? "checking" : p.optBoolean("sure") ? "confirmed" : p.optBoolean("missing") ? "missing" : "unseen").put("looks", 0).put("next", old ? 0 : now + MINUTE);
      }
      for (int i = 0; i < sends.length(); i++) {
        JSONObject s = sends.getJSONObject(i);
        if (!s.optBoolean("in") || !s.optString("state").equals("failed") || !s.optString("text").matches("(?i)Not published.*(claim|copyright).*") || now - s.optLong("end") > 14 * Plan.DAY || register.has(Register.key(s.optString("post"), s.optString("office"), s.optString("to")))) continue;
        posts.put(new JSONObject().put("no", s.optInt("no")).put("at", now).put("office", s.optString("office")).put("to", s.optString("to")).put("post", s.optString("post")).put("title", s.optString("title")).put("stand", "checking").put("again", true).put("next", now + MINUTE));
      }
      d.put("made", 320);
    }
    if (d.optInt("made") < 330) {
      // Nothing is set aside any more: what failed keeps its place and is tried again.
      d.remove("bad");
      JSONArray posts = Store.list(d, "posts");
      for (int i = posts.length() - 1; i >= 0; i--) {
        JSONObject p = posts.getJSONObject(i);
        if (!p.optString("stand").equals("failed")) continue;
        boolean went = register.has(Register.key(p.optString("post"), p.optString("office"), p.optString("to")));
        for (int n = 0; n < posts.length() && !went; n++) went = n != i && Posts.same(posts.getJSONObject(n)).equals(Posts.same(p)) && posts.getJSONObject(n).optString("stand").matches("confirmed|checking");
        if (went) {
          posts.remove(i);
          continue;
        }
        // The day of its first try, not the day on which the app was updated.
        for (int n = 0; n < sends.length(); n++) if (sends.getJSONObject(n).optInt("no") == p.optInt("no")) p.put("at", sends.getJSONObject(n).optLong("at"));
        p.put("stand", "again").put("next", 0);
      }
      d.put("made", 330);
    }
  }

  /** Something the app solved by itself; it stands under "Needs you" for a day, for whoever wants to know. */
  void note(String head, String text) {
    store.edit(d -> {
      JSONArray n = Store.list(d, "notes");
      n.put(new JSONArray().put(System.currentTimeMillis()).put(head).put(text));
      while (n.length() > 40) n.remove(0);
    });
  }

  // -------------------------------------------------------------- small words

  private JSONObject d() {
    return store.live();
  }

  static JSONArray list(JSONObject in, String name) {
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

  List<JSONObject> offices() {
    return all(d(), "offices");
  }

  JSONObject office(String id) {
    for (JSONObject o : offices()) if (o.optString("id").equals(id)) return o;
    return null;
  }

  boolean on() {
    return store.setting("autopilot").equals("1");
  }

  boolean online() {
    return Poster.me == null ? WorkService.online : Poster.me.online();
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

  int per(JSONObject o, String to) {
    if (Rounds.in(o, to)) return Rounds.sites(o).contains(to) ? Math.max(0, rounds.per(o, System.currentTimeMillis())) : 0;
    return o.optString(to).isEmpty() ? 0 : o.optInt(to + "Day", 2);
  }

  long takes(String to) {
    JSONObject t = d().optJSONObject("takes");
    return t == null || t.optLong(to) <= 0 ? (to.equals("fb") ? 4 : to.equals("tt") ? 5 : 11) * MINUTE : t.optLong(to);
  }

  private boolean testing() {
    return Net.check;
  }

  // --------------------------------------------------------------- the line

  /** A picture or an album, not a video. */
  static boolean pictures(JSONObject e) {
    return !e.optBoolean("video");
  }

  /** What an office takes from one of its sources: video, photo or both. */
  private static String take(JSONObject o, String source) {
    if (source.startsWith("phone:")) return "both";
    JSONObject t = o.optJSONObject("take");
    String own = t == null ? "" : t.optString(source);
    // Pictures and albums of Instagram go along by themselves; they are posted to Facebook alone.
    return !own.isEmpty() ? own : Drive.is(source) || source.startsWith(Links.IG) ? "both" : "video";
  }

  /** The office posts pictures: Facebook inside the app is there, and one of its sources gives them. */
  boolean takes(JSONObject o, boolean pictures) {
    if (!pictures) return true;
    if (Rounds.gone(o, "fb")) return false;
    if (index().containsKey("phone:" + o.optString("id"))) return true;
    for (String s : strings(o, "sources")) if (!take(o, s).equals("video")) return true;
    return false;
  }

  /** Some office wants the videos, or the pictures, of this source. */
  boolean wants(String source, boolean pictures) {
    boolean any = false;
    for (JSONObject o : offices()) {
      if (!has(o, source)) continue;
      any = true;
      if (!take(o, source).equals(pictures ? "video" : "photo") && (!pictures || Rounds.in(o, "fb") && !Rounds.gone(o, "fb"))) return true;
    }
    return !any && !pictures;
  }

  /** "" when it can be posted by itself, else what is missing. */
  static String missing(JSONObject e) {
    JSONArray media = e.optJSONArray("media");
    if (e.optBoolean("lost")) return "Its file is gone from the phone. Add it once more.";
    if (media == null || media.length() == 0) return "Its file is not there.";
    JSONArray t = e.optJSONArray("titles");
    if (t == null || t.optString(0).trim().isEmpty()) return "This " + (pictures(e) ? "picture" : "video") + " needs a title first. Tap the title to write one.";
    return "";
  }

  boolean done(JSONObject o, String to, String post) {
    if (register.has(Register.key(post, o.optString("id"), to))) return true;
    // What comes from TikTok stands there already.
    if (to.equals("tt") && post.startsWith(Links.TT + ":")) return true;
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

  /** The videos of one place in their order: those moved up, then the newest. */
  List<JSONObject> line(JSONObject o, String to) {
    List<JSONObject> out = new ArrayList<>();
    if (o.optString(to).isEmpty() || Rounds.gone(o, to)) return out;
    String id = o.optString("id");
    JSONObject top = d().optJSONObject("top");
    long now = System.currentTimeMillis();
    // After a move to this phone: what the old one may have posted stays back until a member answered.
    Set<String> maybe = new HashSet<>();
    JSONArray m = list(d(), "maybe");
    for (int i = 0; i < m.length(); i++) if (m.optJSONArray(i).optString(1).equals(key(id, to))) maybe.add(m.optJSONArray(i).optString(0));
    List<JSONObject> own = new ArrayList<>(index().getOrDefault("phone:" + id, List.of()));
    JSONArray sources = list(o, "sources");
    for (int i = 0; i < sources.length(); i++) own.addAll(index().getOrDefault(sources.optString(i), List.of()));
    for (JSONObject e : own) {
      String post = e.optString("post");
      String take = take(o, e.optString("account"));
      if (pictures(e) ? take.equals("video") || !to.equals("fb") || !Rounds.in(o, to) : take.equals("photo")) continue;
      if (e.optBoolean("unsure") || !missing(e).isEmpty() || e.optString("ai").isEmpty() || done(o, to, post) || maybe.contains(post)) continue;
      if (rests(Register.key(post, id, to), now) || between(e) && (top == null || !top.has(post + "|" + id))) continue;
      out.add(e);
    }
    java.util.function.ToLongFunction<JSONObject> rank =
        e -> top != null && top.has(e.optString("post") + "|" + id) ? Long.MAX_VALUE / 2 + top.optLong(e.optString("post") + "|" + id) : e.optLong("made") > 0 ? e.optLong("made") : e.optLong("at") / 2;
    out.sort((a, b) -> Long.compare(rank.applyAsLong(b), rank.applyAsLong(a)));
    return out;
  }

  /** Came out while the old phone may still have been at work: a member says whether it was posted there. */
  private boolean between(JSONObject e) {
    JSONObject w = d().optJSONObject("window");
    return w != null && e.optLong("made") > w.optLong("from") && e.optLong("made") < w.optLong("to");
  }

  /** Newest first, but what a member moved up before everything. */
  void sort(List<JSONObject> all, String office) {
    JSONObject top = d().optJSONObject("top");
    all.sort(java.util.Comparator.comparingLong(e -> {
      long up = top == null ? 0 : top.optLong(e.optString("post") + "|" + office);
      return -(up > 0 ? Long.MAX_VALUE / 2 + up : e.optLong("made") > 0 ? e.optLong("made") : e.optLong("at") / 2);
    }));
  }

  boolean held(JSONObject o, String to, long now) {
    return held(o, place(key(o.optString("id"), to)), to, now);
  }

  long waits(JSONObject o, String to) {
    return place(key(o.optString("id"), to)).optLong("wait");
  }

  String kind(String k) {
    return place(k).optString("kind");
  }

  List<JSONObject> sends() {
    return all(d(), "sends");
  }

  void changed() {
    engine.changed();
  }

  /** The picture of the office: the one of its Instagram or TikTok. */
  String face(JSONObject o) {
    for (String s : strings(o, "sources")) if (engine.feed.face(s).exists()) return engine.feed.face(s).getPath();
    return "";
  }

  boolean isPressed(JSONObject s) {
    return register.has(Register.key(s.optString("post"), s.optString("office"), s.optString("to")));
  }

  // ------------------------------------------ a video that did not go out

  /** How long it rests before the next try; the last one goes on for good. */
  private static final long[] REST = {10 * MINUTE, 30 * MINUTE, HOUR, 3 * HOUR, 6 * HOUR, 12 * HOUR};

  private JSONObject pace(String mark) {
    JSONObject all = d().optJSONObject("pace");
    return all == null ? null : all.optJSONObject(mark);
  }

  /** It keeps its place in the line and is tried again by itself; with `ask` a member says what happens. */
  void rest(String mark, String why, boolean ask, long most) {
    long now = System.currentTimeMillis();
    store.edit(d -> {
      JSONObject p = Store.map(Store.map(d, "pace"), mark);
      int n = p.optInt("n") + 1;
      long rest = testing() ? 6000L * n : REST[Math.min(n, REST.length) - 1];
      p.put("n", n).put("why", why).put("until", now + Math.max(rest, testing() ? 0 : most));
      if (ask) p.put("ask", true);
      else p.remove("ask");
    });
  }

  private void rested(String mark) {
    if (pace(mark) != null) store.edit(d -> Store.map(d, "pace").remove(mark));
  }

  /** Its turn is not now: it rests after a failed try, or waits for an answer. Everything behind it goes on. */
  private boolean rests(String mark, long now) {
    JSONObject p = pace(mark);
    return p != null && (p.optBoolean("ask") || p.optLong("until") > now);
  }

  /** The file is gone from the phone: the video keeps its place, and comes once more from where it was. */
  void lostFile(JSONObject e) {
    String source = e.optString("account"), post = e.optString("post");
    if (source.startsWith("phone:")) {
      if (e.optBoolean("lost")) return;
      store.edit(d -> e.put("lost", true));
      Call.tell(app, "lost" + e.optString("id"), "A file is gone from the phone", "\"" + list(e, "titles").optString(0) + "\" was added by hand, so only you can add it once more. All others go on.");
      return;
    }
    JSONArray titles = list(e, "titles");
    store.edit(d -> {
      Store.list(d, "fetch").put(new JSONArray().put(source).put(post));
      if (titles.length() > 0) Store.map(d, "words").put(post, new JSONObject().put("titles", titles).put("description", e.optString("description")).put("hashtags", e.optJSONArray("hashtags")).put("own", e.optBoolean("own")).put("ai", e.optString("ai")));
    });
    register.put(post, Register.OPEN);
    engine.delete(e.optString("id"), true);
    note("A file was gone from the phone", "It is fetched once more, the video keeps its place.");
  }

  // ---------------------------------------- a site that has changed its pages

  private JSONObject siteState(String to) {
    JSONObject all = d().optJSONObject("sites");
    JSONObject s = all == null ? null : all.optJSONObject(to);
    return s == null ? new JSONObject() : s;
  }

  /** Several creators failed there one after the other: only one tries it now and then, nobody else is troubled. */
  boolean siteRests(String to, long now) {
    JSONObject s = siteState(to);
    return s.optLong("since") > 0 && now - s.optLong("probe") < (testing() ? 20_000 : 2 * HOUR);
  }

  long siteSince(String to) {
    return siteState(to).optLong("since");
  }

  void siteTried(String to) {
    if (siteState(to).optLong("since") > 0) store.edit(d -> Store.map(Store.map(d, "sites"), to).put("probe", System.currentTimeMillis()));
  }

  private boolean siteFailed(String to, String office, String text, long now) {
    int have = 0;
    for (JSONObject o : offices()) if (Rounds.works(o) && Rounds.sites(o).contains(to)) have++;
    int need = Math.max(2, Math.min(3, have));
    store.edit(d -> {
      JSONObject s = Store.map(Store.map(d, "sites"), to);
      Store.map(s, "by").put(office, now);
      JSONObject by = Store.map(s, "by");
      for (java.util.Iterator<String> i = by.keys(); i.hasNext(); ) if (now - by.optLong(i.next()) > 12 * HOUR) i.remove();
      s.put("why", text);
      if (by.length() >= need && s.optLong("since") == 0) s.put("since", now).put("probe", now);
    });
    JSONObject s = siteState(to);
    if (s.optLong("since") != now) return s.optLong("since") > 0;
    Call.tell(app, "site-" + to, NAME.get(to) + " has changed its page", s.optJSONObject("by").length() + " creators could not post there, one after the other: " + text + ". Their videos keep their place, the other sites go on. The app tries it again every 2 hours. If it stays like this, MultiFace needs an update.");
    return true;
  }

  private void siteWorks(String to) {
    JSONObject s = siteState(to);
    if (s.length() == 0) return;
    if (s.optLong("since") > 0) {
      note(NAME.get(to) + " takes posts again", "All creators go on there.");
      Call.untell(app, "site-" + to);
    }
    store.edit(d -> Store.map(d, "sites").remove(to));
  }

  static String file(JSONObject e) {
    JSONArray m = list(e, "media");
    return m.length() == 0 ? "" : m.optJSONObject(0).optString("uri");
  }

  static String[] files(JSONObject e) {
    JSONArray m = list(e, "media");
    String[] out = new String[m.length()];
    for (int i = 0; i < out.length; i++) out[i] = m.optJSONObject(i).optString("uri");
    return out;
  }

  boolean readable(JSONObject e) {
    for (String f : files(e)) {
      try (java.io.InputStream in = app.getContentResolver().openInputStream(Uri.parse(f))) {
        if (in == null || in.read() < 0) return false;
      } catch (IOException | RuntimeException x) {
        return false;
      }
    }
    return files(e).length > 0;
  }

  boolean held(JSONObject o, JSONObject p, String to, long now) {
    if (to.equals("fb") && !Rounds.in(o, to) && d().optLong("brake") > 0) return true;
    // On a new phone a place waits until its app was chosen again.
    if (o.optJSONObject("link") != null && o.optJSONObject("link").has(to)) return true;
    String kind = p.optString("kind");
    // A plain failure may be over by now, so it is tried again every 2 hours; a sign-in is not.
    return kind.equals("soft") ? now - p.optLong("holdAt") < 2 * HOUR : !kind.isEmpty();
  }

  /**
   * A version of Facebook that has never taken a post from this app is tried by one office
   * first. If its screens are new, one account stands still, not all of them.
   */
  private boolean others(JSONObject o, String to, long now) {
    if (!to.equals("fb") || Rounds.in(o, to)) return false;
    int v = studios.version(o.optString("fb"));
    JSONObject t = d().optJSONObject("trial");
    JSONObject ok = d().optJSONObject("proven");
    return v > 0 && (ok == null || !ok.has("" + v)) && t != null && t.optInt("v") == v && !t.optString("key").equals(key(o.optString("id"), to)) && now - t.optLong("at") < 6 * HOUR;
  }

  boolean young(JSONObject e, long now) {
    return now - e.optLong("made") < NEW;
  }

  /** Every place of the offices that post by themselves, as it stands now. */
  private List<Plan.Place> places(long now) {
    List<Plan.Place> out = new ArrayList<>();
    for (JSONObject o : offices()) {
      if (!o.optBoolean("auto") || !o.optBoolean("started") || o.optBoolean("paused")) continue;
      for (String to : PLACES) {
        int per = Rounds.in(o, to) ? 0 : per(o, to);
        if (per <= 0) continue;
        String k = key(o.optString("id"), to);
        JSONObject p = place(k);
        List<String> line = new ArrayList<>();
        int fresh = 0;
        for (JSONObject e : line(o, to)) {
          if (fresh == line.size() && young(e, now)) fresh++;
          line.add(e.optString("id"));
        }
        out.add(new Plan.Place(k, line, fresh, per, p.optLong("last"), p.optLong("next"), p.optLong("wait"), held(o, p, to, now) || others(o, to, now), takes(to)));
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
    for (JSONObject s : p == null ? List.<JSONObject>of() : all(d(), "sends")) {
      if (s.optString("state").equals("running") && !s.optBoolean("in") && !p.running(s.optInt("no"))) change(s.optInt("no"), x -> x.put("state", "failed").put("text", "The app was closed").put("end", now).put("quiet", true));
    }
    List<Plan.Place> places = places(now);
    boolean on = on();
    for (Plan.Place x : places) {
      // Without videos, or without the autopilot, no turn is missed.
      if (on && !x.line.isEmpty() || x.held || x.turn() >= now - 10 * MINUTE) continue;
      place(x.key, y -> y.put("next", now).put("last", x.last == 0 ? 0 : Math.max(x.last, now - x.share())));
      x.next = now;
      if (x.last > 0) x.last = Math.max(x.last, now - x.share());
    }
    sweep(now);
    keepCopy(now);
    nightly(now);
    ahead(now);
    boolean idle = p == null || !p.busy();
    if (idle && !engine.busy()) engine.moveIn();
    rounds.step(now, on);
    for (JSONObject o : offices()) for (String to : PLACES) if (!to.equals("fb") && !o.optString(to).isEmpty()) studios.ask(o.optString(to), o.optString("name"), false);
    if (!online()) {
      why = "";
      return;
    }
    rewrite(now);
    sheet.step(now);
    gram.step(now);
    if (!app.getSharedPreferences("auto", 0).getBoolean("paused", false)) {
      posts.step(now);
      if (on) talk.step(now);
      if (on) twins.step(now);
      errands.step(now);
    }
    if (p != null && p.free()) {
      if (!p.locked() && !tests.isEmpty() && test(p)) return;
      JSONArray force = list(d(), "force");
      int mine = -1;
      for (int i = 0; i < force.length() && mine < 0; i++) {
        JSONObject x = office(force.getJSONObject(i).optString("office"));
        if (x == null || !Rounds.in(x, force.getJSONObject(i).optString("to"))) mine = i;
      }
      if (mine >= 0 && !p.locked()) {
        int at = mine;
        JSONObject f = force.getJSONObject(at);
        store.edit(d -> Store.list(d, "force").remove(at));
        String wrong = start(p, f.optString("entry"), f.optString("office"), f.optString("to"), false);
        if (!wrong.isEmpty()) note("Post now did not start", (office(f.optString("office")) == null ? "" : office(f.optString("office")).optString("name") + ": ") + wrong);
        return;
      }
      String was = why;
      why = "";
      if (on && d().optLong("rest") < now && now >= open(places, now)) {
        Plan.Place next = Plan.pick(places, now);
        if (next != null) {
          why = p.waits();
          int bar = next.key.indexOf('|');
          if (why.isEmpty()) {
            String wrong = start(p, next.line.get(0), next.key.substring(0, bar), next.key.substring(bar + 1), true);
            if (wrong.isEmpty()) return;
            // The next one takes the turn; this one keeps its place.
            JSONObject x = store.entry(next.line.get(0));
            if (x != null && !readable(x)) lostFile(x);
            else if (x != null) rest(Register.key(x.optString("post"), next.key.substring(0, bar), next.key.substring(bar + 1)), wrong, false, 0);
          }
        }
      }
      if (!was.equals(why)) engine.changed();
    }
    pull(places, now);
  }

  /** The phone posts again from this time on: the day, shared by all posts. */
  private long open(List<Plan.Place> places, long now) {
    long last = d().optLong("lastAt");
    return last <= 0 ? 0 : last + Plan.gap(places, now);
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

  /** Title and caption for one site; each site gets words of its own when there are several titles. */
  String[] words(JSONObject o, JSONObject e, String to) {
    JSONArray titles = list(e, "titles");
    int n = Rounds.in(o, to) && !e.optBoolean("own") ? List.of(PLACES).indexOf(to) : 0;
    String title = titles.optString(n, "").trim();
    if (title.isEmpty()) title = titles.optString(0).trim();
    List<String> tags = new ArrayList<>();
    JSONArray h = list(e, "hashtags");
    for (int i = 0; i < h.length(); i++) tags.add(h.optString(i));
    if (Captions.paid(e.optString("caption")) && !tags.contains("#ad")) tags.add(0, "#ad");
    String more = e.optString("description").trim();
    if (more.equals(title)) more = "";
    more = (more + "\n\n" + o.optString("tail").trim()).trim();
    more = (more + "\n\n" + String.join(" ", tags)).trim();
    if (!to.equals("yt")) return new String[] {title, (title + "\n\n" + more).trim()};
    // Studio takes 100 letters in a title, 5000 in a description, and no < or >.
    return Rounds.in(o, to) ? new String[] {cut(title.replaceAll("[<>\\s]+", " ").trim(), 100), cut(more.replaceAll("[<>]", "").trim(), 4900)} : new String[] {title, more};
  }

  static String cut(String s, int most) {
    if (s.length() <= most) return s;
    int at = s.lastIndexOf(' ', most);
    return s.substring(0, at > most / 2 ? at : Character.isHighSurrogate(s.charAt(most - 1)) ? most - 1 : most).trim();
  }

  /** A site of a round starts: it stands in the list before the page opens. */
  int begun(JSONObject o, JSONObject e, String to, String title, boolean auto) {
    int[] no = {0};
    store.edit(d -> {
      no[0] = d.optInt("sendNo") + 1;
      d.put("sendNo", no[0]);
      JSONArray list = Store.list(d, "sends");
      list.put(new JSONObject().put("no", no[0]).put("entry", e.optString("id")).put("post", e.optString("post")).put("title", title).put("office", o.optString("id")).put("to", to)
          .put("state", "running").put("auto", auto).put("in", true).put("at", System.currentTimeMillis()));
      while (list.length() > 400) list.remove(0);
    });
    store.flush();
    return no[0];
  }

  private String start(Poster p, String entry, String office, String to, boolean auto) throws JSONException {
    JSONObject o = office(office);
    JSONObject e = store.entry(entry);
    if (o == null || e == null) return "The video or its creator was removed.";
    if (o.optString(to).isEmpty()) return "No app is chosen for " + NAME.get(to) + ".";
    if (!missing(e).isEmpty()) return missing(e);
    if (studios.version(o.optString(to)) == 0) {
      hold(key(office, to), "gone", "Its app is not on this phone");
      return "Its app is not on this phone.";
    }
    Uri video = Uri.parse(e.getJSONArray("media").getJSONObject(0).getString("uri"));
    try (java.io.InputStream in = app.getContentResolver().openInputStream(video)) {
      if (in == null || in.read() < 0) throw new IOException("Empty");
    } catch (IOException | RuntimeException x) {
      return "The file of this video is not on the phone any more.";
    }
    String[] w = words(o, e, to);
    String title = w[0];
    String caption = w[1];
    long now = System.currentTimeMillis();
    int[] no = {0};
    store.edit(
        d -> {
          no[0] = d.optInt("sendNo") + 1;
          d.put("sendNo", no[0]);
          JSONArray list = Store.list(d, "sends");
          list.put(
              new JSONObject().put("no", no[0]).put("entry", entry).put("post", e.optString("post")).put("title", title).put("office", office).put("to", to)
                  .put("state", "running").put("auto", auto).put("at", now));
          if (auto) d.put("lastWas", d.optLong("lastAt")).put("lastAt", now);
          int v = to.equals("fb") ? studios.version(o.optString("fb")) : 0;
          if (v > 0 && !Store.map(d, "proven").has("" + v)) d.put("trial", new JSONObject().put("v", v).put("key", key(office, to)).put("at", now));
          while (list.length() > 400) list.remove(0);
        });
    // From here on the phone may go off at any moment: the list says already what is being done.
    store.flush();
    live = "Starting";
    p.begin(new Send(no[0], e.optString("post"), to, o.optString(to), o.optString("page"), title, caption, o.optString("kids").equals("yes"), video, false));
    engine.changed();
    return "";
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
    if (s.optBoolean("in")) store.flush();
  }

  void finished(int no, String state, String text) {
    JSONObject s = send(no);
    String to = s.optString("to");
    String k = key(s.optString("office"), to);
    String mark = Register.key(s.optString("post"), s.optString("office"), to);
    long now = System.currentTimeMillis();
    boolean went = state.equals("shared") || state.equals("look");
    boolean in = s.optBoolean("in");
    change(no, x -> x.put("state", went ? state : "failed").put("text", text).put("end", now).put("quiet", state.equals("wait")));
    if (s.optString("post").isEmpty()) return;
    if (in && !text.startsWith("You stopped it") && !state.equals("wait")) posts.add(s, store.entry(s.optString("entry")), state, text);
    if (went && in) talk.soon(s.optString("office"), to);
    if (went) {
      rested(mark);
      if (in && state.equals("shared")) siteWorks(to);
      register.put(mark, state.equals("shared") ? Register.SHARED : Register.LOOK);
      long from = s.optLong("at");
      place(k, p -> {
        Plan.Place x = new Plan.Place(k, List.of(), 0, Math.max(1, office(s.optString("office")) == null ? 1 : per(office(s.optString("office")), to)), p.optLong("last"), p.optLong("next"), 0, false, 0);
        x.posted(from);
        p.put("last", x.last).put("next", x.next).put("wait", 0).put("fails", 0);
        if (state.equals("shared")) p.put("kind", "").put("hold", "");
        if (in) p.put("wait", 0);
      });
      long took = now - s.optLong("at");
      store.edit(d -> {
        Store.list(d, "log").put(new JSONArray().put(now).put(s.optString("office")).put(to).put(state));
        while (Store.list(d, "log").length() > 1500) Store.list(d, "log").remove(0);
        if (state.equals("shared")) {
          Store.map(d, "takes").put(to, (takes(to) * 4 + took) / 5);
          if (to.equals("fb") && !in && office(s.optString("office")) != null) Store.map(d, "proven").put("" + studios.version(office(s.optString("office")).optString("fb")), true);
          d.remove("trial");
        }
        d.put("row", new JSONArray());
      });
      if (state.equals("shared")) Call.untell(app, k);
    } else if (text.startsWith("You stopped it")) {
      // Stopped is not skipped: it goes on with the others and comes again later.
      rest(mark, "You stopped it", false, HOUR);
    } else if (state.equals("wait")) {
      // The phone or the internet, not the account: no try is lost.
      place(k, p -> p.put("wait", now + (testing() ? 3000 : 5 * MINUTE)));
    } else if (state.equals("held") || state.equals("login") || state.equals("check")) {
      hold(k, state.equals("held") ? "page" : state, text);
      if (state.equals("login") && to.equals("fb") && !in) brake(now);
      if (!to.equals("fb") && !in) studios.ask(office(s.optString("office")) == null ? "" : office(s.optString("office")).optString(to), "", true);
      store.edit(d -> d.remove("trial"));
    } else if (text.toLowerCase(java.util.Locale.ROOT).contains("limit")) {
      // The channel's own limit for the day: not a fault, only a reason to wait.
      place(k, p -> p.put("wait", Plan.tomorrow(now)));
    } else failed(k, mark, text, now);
    // Nothing went out: the turn passes to the next account right away, the day is not a post shorter.
    if (!went && s.optBoolean("auto") && !in) store.edit(d -> d.put("lastAt", d.optLong("lastWas")));
    store.flush();
    engine.changed();
  }

  // ------------------------------------------ is everything set up rightly?

  /** Opens the Facebook app of an office as for a post, reads the name of its Page and closes it again. */
  private boolean test(Poster p) throws JSONException {
    String id = tests.iterator().next();
    JSONObject o = office(id);
    if (o == null || o.optString("fb").isEmpty()) {
      tests.remove(id);
      return false;
    }
    for (JSONObject e : entries()) {
      if (!pictures(e)) {
        tests.remove(id);
        live = "Reading the name of the Page";
        p.begin(new Send(0, "", "fb", o.optString("fb"), o.optString("page"), "", "x", false, Uri.parse(e.getJSONArray("media").getJSONObject(0).getString("uri")), true));
        engine.changed();
        return true;
      }
    }
    return false;
  }

  private static String sure(JSONObject o) {
    return o.optString("fb") + " " + o.optString("page");
  }

  void checked(Send j, String wrong) {
    for (JSONObject o : offices()) {
      if (!o.optString("fb").equals(j.app()) || !o.optString("page").equals(j.page())) continue;
      store.edit(d -> o.put("sure", sure(o)).put("wrong", wrong));
      if (wrong.isEmpty() && place(key(o.optString("id"), "fb")).optString("kind").matches("page|login|gone")) release(o.optString("id"), "fb");
    }
    engine.changed();
  }

  /** Looks at everything of an office anew; nothing is posted. */
  void check(String id) {
    JSONObject o = office(id);
    if (o == null) return;
    studios.forget();
    store.edit(d -> {
      o.remove("sure");
      o.remove("wrong");
    });
    for (String s : strings(o, "sources")) if (System.currentTimeMillis() - engine.feed.of(s).optLong("at") > 10 * MINUTE || !engine.feed.of(s).optString("error").isEmpty()) wanted.add(s);
    if (!o.optString("fb").isEmpty() && !Rounds.in(o, "fb")) tests.add(id);
    if (Rounds.any(o)) rounds.look();
    for (String to : PLACES) if (!to.equals("fb") && !o.optString(to).isEmpty()) studios.ask(o.optString(to), o.optString("name"), true);
    tick();
  }

  /** What is known about each part: state is ok, bad, run or wait. */
  JSONObject checks(String id) throws JSONException {
    JSONObject o = office(id);
    JSONArray rows = new JSONArray();
    long now = System.currentTimeMillis();
    for (String s : strings(o, "sources")) {
      JSONObject f = engine.feed.of(s);
      String error = f.optString("error");
      int n = engine.feed.items(s).length();
      boolean busy = wanted.contains(s) || engine.feed.now().equals(s);
      boolean closed = closed(s, now);
      String state = busy && !closed ? "run" : closed || !error.isEmpty() ? "bad" : n > 0 ? "ok" : f.optLong("at") > 0 ? "bad" : "wait";
      String text = switch (state) {
        case "run" -> "Reading the profile";
        case "ok" -> (n == 1 ? "1 video" : n + " videos") + " found, the newest from " + day(Plan.posted(engine.feed.items(s).optJSONObject(0).optString("p")), now);
        case "wait" -> "It is read in a moment";
        default -> closed || error.matches("login|check") ? "Sign in to " + (s.startsWith(Links.TT) ? "TikTok" : "Instagram") + " with the testing account first" : error.equals("slow") ? "The page took too long. Check again." : "No video was found. Is the name right?";
      };
      rows.put(new JSONObject().put("to", "from").put("head", "@" + s.substring(s.indexOf(':') + 1) + (s.startsWith(Links.TT) ? ", TikTok" : "")).put("state", state).put("text", text));
    }
    for (String to : PLACES) {
      String app_ = o.optString(to);
      if (app_.isEmpty()) continue;
      JSONObject r = new JSONObject().put("to", to).put("app", app_);
      if (Rounds.in(o, to)) {
        JSONObject g = o.optJSONObject("signed");
        String kind = kind(key(id, to));
        boolean ok = g != null && g.optBoolean(to);
        r.put("head", to.equals("fb") && !o.optString("page").isEmpty() ? "Page: " + o.optString("page") : NAME.get(to)).put("in", true)
            .put("state", ok && kind.isEmpty() ? to.equals("fb") && o.optString("page").isEmpty() ? "bad" : "ok" : "bad")
            .put("text", !kind.isEmpty() ? place(key(id, to)).optString("hold") : !ok ? "Not signed in" : to.equals("fb") && o.optString("page").isEmpty() ? "Write its Page name in its settings" : "Signed in, inside its closed profile");
        rows.put(r.put("office", id));
        continue;
      }
      if (studios.version(app_) == 0) r.put("state", "bad").put("head", NAME.get(to)).put("text", "This app is not on the phone: " + app_);
      else if (to.equals("fb")) {
        boolean known = o.optString("sure").equals(sure(o));
        r.put("head", "Page: " + o.optString("page"));
        if (known) r.put("state", o.optString("wrong").isEmpty() ? "ok" : "bad").put("text", o.optString("wrong").isEmpty() ? "This Facebook shows the same name" : o.optString("wrong"));
        else if (Poster.me == null) r.put("state", "bad").put("text", "Turn on the helper in Phone first");
        else if (!tests.contains(id)) r.put("state", "run").put("text", "Facebook is opened and read");
        else r.put("state", entries().isEmpty() ? "wait" : "run").put("text", entries().isEmpty() ? "Checked as soon as the first video is here" : "Facebook is opened in a moment");
      } else {
        Studios.State s = studios.of(app_);
        r.put("head", NAME.get(to) + (s != null && !s.who().isEmpty() ? ": " + s.who() : ""));
        if (s == null || s.signed() < 0) r.put("state", "wait").put("text", "Open this Studio once and sign in, then check again");
        else if (s.signed() == 0) r.put("state", "bad").put("text", "It is signed out");
        else r.put("state", "ok").put("text", "Signed in" + (s.country().isEmpty() ? ", phone internet" : ", through " + s.country()));
      }
      rows.put(r);
    }
    return new JSONObject().put("office", id).put("rows", rows);
  }

  private static String day(long at, long now) {
    long n = Plan.day(now) - Plan.day(at);
    return n <= 0 ? "today" : n == 1 ? "yesterday" : n + " days ago";
  }

  /** A Studio answered: one that was signed in again goes on by itself, one that is signed out is told before its turn. */
  private void heard() {
    for (JSONObject o : offices()) {
      for (String to : PLACES) {
        Studios.State s = o.optString(to).isEmpty() ? null : studios.of(o.optString(to));
        if (s == null) continue;
        String k = key(o.optString("id"), to);
        String kind = place(k).optString("kind");
        if (s.signed() == 1 && kind.equals("login")) release(o.optString("id"), to);
        if (s.signed() == 0 && kind.isEmpty() && o.optBoolean("auto") && o.optBoolean("started")) hold(k, "login", "Its Studio is signed out");
      }
    }
    engine.changed();
  }

  /** A look into an account found it signed out, or a check in front of it. */
  void stopped(String office, String to, String kind, String text) {
    JSONObject o = office(office);
    if (o == null || !Rounds.in(o, to) || Rounds.gone(o, to) || !kind(key(office, to)).isEmpty()) return;
    hold(key(office, to), kind, text);
  }

  private void failed(String k, String mark, String text, long now) {
    boolean video = text.startsWith("Not published");
    int bar = k.indexOf('|');
    String office = k.substring(0, bar), to = k.substring(bar + 1);
    boolean in = office(office) != null && Rounds.in(office(office), to);
    rest(mark, text, video, 0);
    if (video) Call.tell(app, "refused" + mark, (office(office) == null ? "" : office(office).optString("name") + ": ") + NAME.get(to) + " did not take a video", text + ". Everything else goes on. Open MultiFace, Needs you.");
    boolean site = !video && in && siteFailed(to, office, text, now);
    place(k, p -> {
      p.put("wait", now + (testing() ? 1 : 20) * MINUTE);
      if (!video && !site) p.put("fails", p.optInt("fails") + 1);
    });
    if (video || site) return;
    // Different places failing one after the other: the phone or the internet, not the accounts.
    store.edit(d -> {
      JSONArray row = Store.list(d, "row");
      for (int i = row.length() - 1; i >= 0; i--) if (row.optString(i).equals(k)) row.remove(i);
      row.put(k);
      Set<String> sites = new HashSet<>();
      for (int i = 0; i < row.length(); i++) sites.add(row.optString(i).substring(row.optString(i).indexOf('|') + 1));
      // At one site alone it is that site, not the phone.
      if (row.length() >= 3 && (!in || sites.size() > 1)) {
        for (int i = 0; i < row.length(); i++) Store.map(Store.map(d, "places"), row.optString(i)).put("fails", 0);
        d.put("rest", now + 30 * MINUTE).put("row", new JSONArray());
      }
    });
    if (d().optLong("rest") > now) {
      Call.tell(app, "rest", "3 accounts failed in a row", "It is most likely the phone or the internet. Posting rests for 30 minutes and then goes on by itself.");
    } else if (place(k).optInt("fails") >= 3 || !place(k).optString("kind").isEmpty()) hold(k, "soft", text);
  }

  void hold(String k, String kind, String text) {
    place(k, p -> p.put("kind", kind).put("hold", text).put("holdAt", System.currentTimeMillis()).put("fails", 0));
    int bar = k.indexOf('|');
    JSONObject o = office(k.substring(0, bar));
    if (o != null) {
      Call.tell(app, k, o.optString("name") + " on " + NAME.get(k.substring(bar + 1)) + " has stopped", text + ". Everything else goes on.");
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
    Call.tell(app, "brake", "Facebook posting has stopped", n + " Facebook accounts asked for a sign-in within an hour. YouTube goes on. Look at them, then press Go on.");
  }

  // ------------------------------------------------------------- the backup

  void pulled() {
    pulledAt = System.currentTimeMillis();
  }

  void siteStopped(String site, String tester, String state) {
    store.edit(d -> Store.map(d, "stopped").put(Testers.key(site, tester), state));
    store.flush();
    Call.tell(app, "site" + Testers.key(site, tester), site.equals(Links.IG) ? "Instagram needs you" : "TikTok needs you", "A testing account has to sign in again. Posting goes on from the backup, but its creators get no new video.");
  }

  private boolean closed(String source, long now) {
    if (Drive.is(source)) return engine.feed.of(source).optString("error").matches("login|room") && now - engine.feed.of(source).optLong("at") < FRESH - 30 * MINUTE;
    String site = Feed.site(source);
    String tester = engine.testers.reader(source);
    if (engine.testers.stopped(site, tester)) return true;
    if (site.equals(Links.IG) && !Engine.signedIn(site, tester)) return true;
    return store.pausedUntil(Testers.key(site, tester)) > now;
  }

  private void pull(List<Plan.Place> places, long now) {
    if (!engine.open()) return;
    String bare = faceless(now);
    if (now - pulledAt < (testing() ? 1500 : bare.isEmpty() ? 90_000 : 12_000) && wanted.isEmpty()) return;
    for (Engine.Job j : engine.jobs) if (j.state.equals("waiting")) return;
    if (wanted.isEmpty() && full()) return;
    if (engine.page() == null || engine.showingSite()) return;
    if (!bare.isEmpty() && wanted.isEmpty()) {
      engine.feed.check(bare, 0);
      return;
    }
    Runnable work = work(places, now);
    if (work != null) work.run();
  }

  /** A profile whose name and picture are not here yet: every office is known by its face at once. */
  private String faceless(long now) {
    for (JSONObject o : offices()) for (String s : strings(o, "sources")) if (engine.feed.faceless(s, now) && !closed(s, now)) return s;
    return "";
  }

  /** The phone's room is kept for the phone. */
  boolean full() {
    return !testing() && app.getFilesDir().getUsableSpace() < ROOM;
  }

  /** The words that a video had before it was fetched anew. */
  boolean kept(JSONObject e) {
    JSONObject all = d().optJSONObject("words");
    JSONObject w = all == null ? null : all.optJSONObject(e.optString("post"));
    if (w == null || list(w, "titles").length() == 0) return false;
    store.edit(d -> {
      e.put("titles", w.getJSONArray("titles")).put("description", w.optString("description")).put("hashtags", list(w, "hashtags")).put("own", w.optBoolean("own")).put("ai", w.optString("ai").isEmpty() ? "ok" : w.optString("ai"));
      Store.map(d, "words").remove(e.optString("post"));
    });
    return true;
  }

  private Runnable bring(String source, String post) {
    if (!Drive.is(source)) return () -> engine.bring(source, post, Feed.link(source, post.substring(post.indexOf(':') + 1)));
    JSONArray items = engine.feed.items(source);
    for (int i = 0; i < items.length(); i++) {
      JSONObject x = items.optJSONObject(i);
      if (x.optString("p").equals(post)) return () -> engine.drive.bring(source, x);
    }
    return null;
  }

  private Runnable work(List<Plan.Place> places, long now) {
    // A video whose file was gone keeps its place, so it comes first.
    JSONArray fetch = list(d(), "fetch");
    for (int i = 0; i < fetch.length(); i++) {
      JSONArray x = fetch.optJSONArray(i);
      if (closed(x.optString(0), now)) continue;
      int at = i;
      store.edit(d -> Store.list(d, "fetch").remove(at));
      Runnable r = register.has(x.optString(1)) || engine.coming(x.optString(1)) ? null : bring(x.optString(0), x.optString(1));
      if (r != null) return r;
      break;
    }
    if (!wanted.isEmpty()) {
      String source = wanted.iterator().next();
      wanted.remove(source);
      if (!closed(source, now)) return () -> engine.feed.check(source, 5);
    }
    // The office whose turn is near may have a new video just now.
    if (on()) {
      List<Plan.Slot> near = new ArrayList<>(Plan.forecast(places, now, d().optLong("lastAt"), 2));
      for (Plan.Slot x : rounds.slots(now, 1)) if (x.at() - now < 20 * MINUTE) near.add(x);
      for (Plan.Slot n : near) {
        if (n.at() - now > 20 * MINUTE) continue;
        JSONObject o = office(n.key().substring(0, n.key().indexOf('|')));
        for (String source : strings(o, "sources")) {
          if (now - engine.feed.of(source).optLong("at") > SOON && engine.feed.of(source).optString("error").isEmpty() && !closed(source, now)) return () -> engine.feed.check(source, 0);
        }
      }
    }
    JSONObject best = null;
    boolean kind = false;
    double cover = DAYS;
    for (JSONObject o : offices()) {
      if (!o.optBoolean("auto") || !o.optBoolean("started")) continue;
      double days = Math.max(cover(o, places), pics(o));
      JSONArray sources = list(o, "sources");
      for (int i = 0; days >= 0 && i < sources.length(); i++) {
        String source = sources.optString(i);
        if (now - engine.feed.of(source).optLong("at") > FRESH && !closed(source, now)) {
          return () -> engine.feed.check(source, unsure(source) ? 5 : 0);
        }
      }
      for (boolean p : new boolean[] {false, true}) {
        double have = p ? pics(o) : cover(o, places);
        if (have >= 0 && have < cover && candidate(o, now, p) != null) {
          best = o;
          kind = p;
          cover = have;
        }
      }
    }
    // A new video goes before a full backup.
    for (JSONObject o : offices()) {
      if (!o.optBoolean("auto") || !o.optBoolean("started")) continue;
      String[] v = cover(o, places) < 0 ? null : candidate(o, now, false);
      String[] c = v == null && pics(o) >= 0 && pics(o) < DAYS ? candidate(o, now, true) : v;
      // What lies in a folder is not news of today, it waits for its turn.
      if (c != null && !Drive.is(c[0]) && now - Plan.posted(c[1]) < NEW) {
        best = o;
        kind = c != v;
        break;
      }
    }
    if (best != null) {
      String[] c = candidate(best, now, kind);
      return bring(c[0], c[1]);
    }
    // Nothing left to fetch, but the profile goes further down.
    for (JSONObject o : offices()) {
      double days = o.optBoolean("auto") && o.optBoolean("started") ? cover(o, places) : -1;
      JSONArray sources = list(o, "sources");
      for (int i = 0; days >= 0 && days < DAYS && i < sources.length(); i++) {
        String source = sources.optString(i);
        JSONObject f = engine.feed.of(source);
        if (!Drive.is(source) && !f.optBoolean("end") && now - f.optLong("deep") > 12 * HOUR && !closed(source, now)) {
          int rounds = Math.min(40, engine.feed.items(source).length() / 12 + 6);
          return () -> engine.feed.check(source, rounds);
        }
      }
    }
    return null;
  }

  /** For how many days the office has videos; -1 when it posts nowhere. */
  private double cover(JSONObject o, List<Plan.Place> places) {
    double days = -1;
    if (Rounds.works(o)) {
      long now = System.currentTimeMillis();
      // An account that warms up without posts gathers its videos for later.
      int per = Math.max(1, rounds.per(o, now));
      boolean any = strings(o, "sources").isEmpty();
      for (String s : strings(o, "sources")) any |= !take(o, s).equals("photo");
      for (String to : any ? Rounds.sites(o) : List.<String>of()) {
        if (held(o, to, now)) continue;
        double n = (double) count(line(o, to), false) / per;
        days = days < 0 ? n : Math.min(days, n);
      }
    }
    for (Plan.Place p : places) {
      if (!p.key.startsWith(o.optString("id") + "|")) continue;
      double n = (double) p.line.size() / p.per;
      days = days < 0 ? n : Math.min(days, n);
    }
    return days;
  }

  private static int count(List<JSONObject> all, boolean pictures) {
    int n = 0;
    for (JSONObject e : all) if (pictures(e) == pictures) n++;
    return n;
  }

  /** For how many days the office has pictures; -1 when it posts none. */
  private double pics(JSONObject o) {
    long now = System.currentTimeMillis();
    if (!Rounds.works(o) || !Rounds.sites(o).contains("fb") || !takes(o, true) || held(o, "fb", now)) return -1;
    return (double) count(line(o, "fb"), true) / Math.max(1, o.optInt("pics", 1));
  }

  /** The newest video of the office that is not here yet and still has somewhere to go. */
  private String[] candidate(JSONObject o, long now, boolean pictures) {
    String[] best = null;
    JSONArray sources = list(o, "sources");
    for (int i = 0; i < sources.length(); i++) {
      String source = sources.optString(i);
      if (closed(source, now) || take(o, source).equals(pictures ? "video" : "photo")) continue;
      JSONArray items = engine.feed.items(source);
      for (int n = 0; n < items.length(); n++) {
        JSONObject x = items.optJSONObject(n);
        String post = x.optString("p");
        if (x.optString("k").equals("p") != pictures || x.optInt("f") >= 9 || x.optInt("f") >= 2 && now - x.optLong("fa") < 12 * HOUR || register.has(post) || engine.coming(post)) continue;
        boolean open = false;
        for (String to : PLACES) open |= (!pictures || to.equals("fb") && Rounds.in(o, to)) && !Rounds.gone(o, to) && (per(o, to) > 0 || Rounds.sites(o).contains(to)) && !done(o, to, post);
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
    Call.tell(app, "file", "A video could not be added", "It is not an MP4 video, or it could not be cleaned.");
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
        if (o.optString(to).isEmpty() || pictures(e) && !(to.equals("fb") && Rounds.in(o, to))) continue;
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
    if (!on()) return;
    for (JSONObject o : offices()) {
      double days = cover(o, places(now));
      if (days >= 3) store.edit(d -> o.put("full", true));
      else if (days >= 0 && days < 2 && o.optBoolean("full")) {
        store.edit(d -> o.put("full", false));
        Call.tell(app, "stock" + o.optString("id"), o.optString("name") + " runs out of videos", "The backup is enough for less than 2 days. Add videos from the phone, or look at the testing account.");
      }
    }
  }

  // ------------------------------------------------------ a copy of the register

  private static final String[] SET = {"language", "style", "keep", "awake", "sound", "gallery", "work", "gap", "most", "asleep", "boot", "talk", "tell", "hearts", "nightly", "gramDone", "gramBad", "gramDay", "gramOff", "gramWeek", "gramVault"};

  /** The offices without their proxies, which only the locked backup holds. */
  private JSONArray bare() throws JSONException {
    JSONArray all = new JSONArray(list(d(), "offices").toString());
    for (int i = 0; i < all.length(); i++) {
      if (all.getJSONObject(i).has("room")) all.getJSONObject(i).getJSONObject("room").remove("proxy");
      // Nobody reads the addresses of the accounts in a file that is not locked.
      all.getJSONObject(i).remove("mail");
    }
    return all;
  }

  JSONObject copy() throws JSONException {
    JSONObject s = new JSONObject();
    for (String k : SET) s.put(k, store.setting(k));
    JSONArray plan = new JSONArray();
    long now = System.currentTimeMillis();
    for (Plan.Slot x : slots(now, 1500)) if (x.at() < now + 14 * Plan.DAY && store.entry(x.video()) != null) {
      JSONObject o = office(x.key().substring(0, x.key().indexOf('|')));
      plan.put(new JSONArray().put(store.entry(x.video()).optString("post")).put(x.key()).put(x.at()).put(o == null ? "" : words(o, store.entry(x.video()), x.key().substring(x.key().indexOf('|') + 1))[0]));
    }
    JSONObject times = new JSONObject();
    for (JSONObject o : offices()) for (String to : PLACES) {
      JSONObject p = place(key(o.optString("id"), to));
      if (p.optLong("last") > 0) times.put(key(o.optString("id"), to), new JSONArray().put(p.optLong("last")).put(p.optLong("next")));
    }
    return new JSONObject().put("multiface", 2).put("at", now).put("plan", plan).put("times", times).put("posts", register.count(Register.SHARED)).put("offices", bare()).put("accounts", list(d(), "accounts")).put("past", past()).put("settings", s).put("register", register.text());
  }

  /** Lies in Downloads, outside the app, so a new installation can take it up again. */
  private void keepCopy(long now) {
    if (now - copiedAt < (copied == register.changes ? 12 : 1) * HOUR || offices().isEmpty()) return;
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

  /** Takes up a file of this app. Its offices wait until their apps are chosen on this phone. */
  String restore(String text) {
    try {
      JSONObject c = new JSONObject(text);
      if (!c.has("multiface")) return "This is not a MultiFace file.";
      boolean empty = offices().isEmpty();
      long now = System.currentTimeMillis();
      Set<String> here = new HashSet<>();
      for (JSONObject o : offices()) here.add(o.optString("id"));
      Set<String> fresh = new HashSet<>();
      List<JSONObject> come = new ArrayList<>();
      for (JSONObject o : all(c, "offices")) {
        // Only what this app writes itself is taken; the file may have been in other hands.
        if (!o.optString("id").matches("\\w{1,40}") || !here.add(o.optString("id"))) continue;
        boolean ok = true;
        for (String s : strings(o, "sources")) ok &= s.matches("(instagram|tiktok):[\\w.]{1,60}|drive:[\\w-]{10,80}");
        JSONObject link = new JSONObject();
        for (String to : PLACES) {
          if (!o.optString(to).matches("[\\w.]*")) ok = false;
          else if (!o.optString(to).isEmpty() && !Rounds.in(o, to)) link.put(to, true);
        }
        if (!ok) continue;
        o.remove("sure");
        o.remove("wrong");
        if (link.length() > 0) o.put("link", link);
        fresh.add(o.optString("id"));
        come.add(o);
      }
      register.add(c.getString("register"));
      // What the other phone may have posted after it wrote this file.
      JSONArray maybe = new JSONArray();
      JSONArray plan = list(c, "plan");
      for (int i = 0; i < plan.length(); i++) {
        JSONArray x = plan.getJSONArray(i);
        int bar = x.getString(1).indexOf('|');
        if (bar < 0 || x.getLong(2) > now || !fresh.contains(x.getString(1).substring(0, bar))) continue;
        if (x.getString(0).matches("[\\w:.-]+") && !register.has(x.getString(0) + "|" + x.getString(1))) maybe.put(x);
      }
      store.edit(d -> {
        for (JSONObject o : come) Store.list(d, "offices").put(o);
        JSONObject times = c.optJSONObject("times");
        for (java.util.Iterator<String> i = times == null ? java.util.Collections.emptyIterator() : times.keys(); i.hasNext(); ) {
          String k = i.next();
          if (k.indexOf('|') > 0 && fresh.contains(k.substring(0, k.indexOf('|')))) Store.map(Store.map(d, "places"), k).put("last", times.getJSONArray(k).getLong(0)).put("next", now);
        }
        Set<String> known = new HashSet<>();
        JSONArray a = Store.list(d, "accounts");
        for (int i = 0; i < a.length(); i++) known.add(a.optString(i));
        JSONArray b = list(c, "accounts");
        for (int i = 0; i < b.length(); i++) if (b.optString(i).matches("(instagram|tiktok):[\\w.]{1,60}") && known.add(b.optString(i))) a.put(b.optString(i));
        JSONObject old = c.optJSONObject("past");
        for (java.util.Iterator<String> i = old == null ? java.util.Collections.emptyIterator() : old.keys(); i.hasNext(); ) {
          String k = i.next();
          if (!Store.map(d, "past").has(k)) Store.map(d, "past").put(k, old.get(k));
        }
        JSONObject s = c.optJSONObject("settings");
        for (String k : SET) if (s != null && !s.optString(k).isEmpty()) Store.map(d, "settings").put(k, s.optString(k));
        if (maybe.length() > 0) d.put("maybe", maybe).put("maybeAt", c.optLong("at"));
      });
      JSONObject full = c.optJSONObject("full");
      if (empty && full != null) whole(full, c.optLong("at"), now);
      store.flush();
      studios.forget();
      return "";
    } catch (JSONException | IOException e) {
      return "This file could not be read.";
    }
  }

  /** What the locked file holds beside the offices: a fresh phone goes on exactly where the other one was. */
  private void whole(JSONObject full, long at, long now) {
    store.edit(d -> {
      JSONObject was = full.optJSONObject("data");
      for (String k : Vault.WHOLE) if (was != null && was.has(k)) d.put(k, was.get(k));
      for (JSONObject s : all(d, "sends")) if (s.optString("state").equals("running")) s.put("state", "failed").put("quiet", true);
      // What the old phone planned after it wrote this file: each account is asked by itself whether it is there.
      JSONArray maybe = list(d, "maybe");
      JSONArray left = new JSONArray();
      int no = d.optInt("sendNo");
      for (int i = 0; i < maybe.length(); i++) {
        JSONArray x = maybe.getJSONArray(i);
        int bar = x.getString(1).indexOf('|');
        JSONObject o = office(x.getString(1).substring(0, bar));
        String to = x.getString(1).substring(bar + 1);
        if (o == null || !Rounds.in(o, to) || x.optString(3).isEmpty()) {
          left.put(x);
          continue;
        }
        Store.list(d, "posts").put(new JSONObject().put("no", ++no).put("at", x.getLong(2)).put("office", o.optString("id")).put("to", to).put("post", x.getString(0)).put("title", x.optString(3)).put("stand", "checking").put("again", true).put("next", now + (testing() ? 4000 : 2 * MINUTE)));
      }
      d.put("sendNo", no);
      d.remove("maybe");
      if (left.length() > 0) d.put("maybe", left);
      // A video that came out in these hours may have gone out there too, and no list knows its new title.
      if (now - at > 20 * MINUTE) d.put("window", new JSONObject().put("from", at - 10 * MINUTE).put("to", now));
      d.put("onAt", now).put("restored", new JSONObject().put("at", at).put("now", now));
    });
    // Until an account has answered, the video stays back.
    for (JSONObject p : posts.all()) if (p.optBoolean("again")) register.put(Register.key(p.optString("post"), p.optString("office"), p.optString("to")), Register.LOOK);
  }

  /** The answer about the videos that came out between the backup and the new phone. */
  void window(boolean went) {
    JSONObject w = d().optJSONObject("window");
    if (w == null) return;
    if (went) for (JSONObject x : between()) for (String to : PLACES) {
      String mark = Register.key(x.optString("post"), x.optString("office"), to);
      if (!register.has(mark)) register.put(mark, Register.OLD);
    }
    store.edit(d -> d.remove("window"));
  }

  /** Those videos, once for each creator. */
  private List<JSONObject> between() {
    List<JSONObject> out = new ArrayList<>();
    if (d().optJSONObject("window") == null) return out;
    JSONObject top = d().optJSONObject("top");
    for (JSONObject o : offices()) for (JSONObject e : entries()) {
      if (!has(o, e.optString("account")) || !between(e) || top != null && top.has(e.optString("post") + "|" + o.optString("id"))) continue;
      boolean open = false;
      for (String to : PLACES) open |= !o.optString(to).isEmpty() && !done(o, to, e.optString("post"));
      try {
        if (open) out.add(new JSONObject().put("post", e.optString("post")).put("office", o.optString("id")).put("id", e.optString("id")).put("title", list(e, "titles").optString(0)));
      } catch (JSONException x) {
        // Plain words always go in.
      }
    }
    return out;
  }

  /** The posts that the old phone may have made: counted as posted, or free to go. */
  void maybe(boolean went) {
    Map<String, Register.Mark> marks = new HashMap<>();
    JSONArray m = list(d(), "maybe");
    for (int i = 0; went && i < m.length(); i++) {
      JSONArray x = m.optJSONArray(i);
      if (x != null && !register.has(x.optString(0) + "|" + x.optString(1))) marks.put(x.optString(0) + "|" + x.optString(1), new Register.Mark(Register.OLD, System.currentTimeMillis()));
    }
    register.putAll(marks);
    store.edit(d -> {
      d.remove("maybe");
      d.remove("maybeAt");
    });
  }

  /** The app of a place on this phone; from now on it posts there. */
  String link(String id, String to, String pack) {
    JSONObject o = office(id);
    if (o == null) return "";
    if (pack.equals(Rounds.IN)) return "";
    if (studios.version(pack) == 0) return "This app is not on the phone.";
    for (JSONObject x : offices()) {
      boolean waits = x.optJSONObject("link") != null && x.optJSONObject("link").has(to);
      if (x != o && !waits && x.optString(to).equals(pack)) return "This app already belongs to " + x.optString("name") + ".";
    }
    store.edit(d -> {
      o.put(to, pack);
      JSONObject l = o.optJSONObject("link");
      if (l != null) l.remove(to);
      if (l != null && l.length() == 0) o.remove("link");
      o.remove("sure");
      o.remove("wrong");
    });
    if (to.equals("fb")) tests.add(id);
    else studios.ask(pack, o.optString("name"), true);
    release(id, to);
    return "";
  }

  /** How many videos wait for their turn. */
  int inLine() {
    Set<String> all = new HashSet<>();
    for (JSONObject o : offices()) for (String to : PLACES) for (JSONObject e : line(o, to)) all.add(e.optString("id"));
    return all.size();
  }

  // ------------------------------------------------------- what needs a hand

  /** Everything that only a person can do, one line each. The same is on the page "Needs you". */
  List<String> needs(long now) {
    List<String> out = new ArrayList<>();
    if (!on()) return out;
    JSONObject stopped = d().optJSONObject("stopped");
    for (java.util.Iterator<String> i = stopped == null ? java.util.Collections.emptyIterator() : stopped.keys(); i.hasNext(); ) out.add("Sign in to the testing account on " + (i.next().startsWith("tiktok") ? "TikTok" : "Instagram"));
    for (JSONObject o : offices()) {
      if (o.optBoolean("paused")) continue;
      String name = o.optString("name");
      for (String to : PLACES) {
        String kind = Rounds.gone(o, to) || o.optString(to).isEmpty() ? "" : kind(key(o.optString("id"), to));
        if (!kind.isEmpty() && !kind.equals("soft")) out.add(name + ", " + NAME.get(to) + ": " + place(key(o.optString("id"), to)).optString("hold"));
      }
      if (o.optLong("down") > 0 && now - o.optLong("down") > 15 * MINUTE) out.add(name + ": its proxy is down");
      long ends = ends(o);
      if (ends > 0 && ends - now < 3 * Plan.DAY) out.add(name + ": its proxy " + (ends < now ? "is not paid any more" : "ends " + Paper.day(ends)));
      if (Twins.on(o) && o.optInt("twinBad") > 2) out.add(name + ": the search on YouTube does not open, so nothing is posted there");
      if (quietFor(o, now) > 0) out.add(name + ": no confirmed post for " + quietFor(o, now) + " days");
    }
    long week = now - 8 * Plan.DAY;
    for (JSONObject p : posts.all()) {
      JSONObject o = office(p.optString("office"));
      if (o != null && p.optLong("at") > week && Posts.WORD.containsKey(p.optString("stand"))) out.add(o.optString("name") + ", " + NAME.get(p.optString("to")) + ": \"" + cut(p.optString("title").replaceAll("\\s+", " "), 40) + "\" " + Posts.WORD.get(p.optString("stand")));
    }
    for (JSONObject e : entries()) if (e.optBoolean("lost")) out.add("Add the file of \"" + list(e, "titles").optString(0) + "\" once more");
    if (weak()) out.add("Put the phone on its charger, " + battery()[0] + " % is left");
    return out;
  }

  /** The day until which its proxy is paid, as the member wrote it; 0 when there is none. */
  private static long ends(JSONObject o) {
    try {
      return o.optString("paidTo").isEmpty() ? 0 : java.time.LocalDate.parse(o.optString("paidTo")).atTime(23, 59).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
    } catch (java.time.DateTimeException e) {
      return 0;
    }
  }

  /** Days without a confirmed post, from the second one on, for a creator that should post; else 0. */
  int quietFor(JSONObject o, long now) {
    if (!Rounds.works(o) || rounds.per(o, now) == 0) return 0;
    boolean in = false;
    for (String to : Rounds.sites(o)) in |= Rounds.in(o, to);
    if (!in) return 0;
    long last = Math.max(Math.max(posts.last(o.optString("id")), o.optLong("since")), Math.max(d().optLong("madeAt"), Math.max(d().optLong("onAt"), o.optLong("resumed"))));
    return now - last < 2 * Plan.DAY ? 0 : (int) ((now - last) / Plan.DAY);
  }

  /** [percent, 1 when a charger is in]. */
  int[] battery() {
    android.content.Intent b = app.registerReceiver(null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
    if (b == null) return new int[] {100, 1};
    return new int[] {b.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 100) * 100 / Math.max(1, b.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)), b.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) == 0 ? 0 : 1};
  }

  boolean weak() {
    int[] b = battery();
    return b[1] == 0 && b[0] <= 25;
  }

  private long lookedAt;

  /** Now and then: what goes wrong slowly, before it stops anything. */
  private void ahead(long now) {
    if (now - lookedAt < (testing() ? 10_000 : 10 * MINUTE)) return;
    lookedAt = now;
    if (d().optLong("madeAt") == 0) store.edit(d -> d.put("madeAt", now));
    if (!on()) return;
    if (weak()) Call.tell(app, "charger", "Put the phone on its charger", battery()[0] + " % is left. When it goes off, nothing is posted until it is on again.");
    else Call.untell(app, "charger");
    String today = java.time.LocalDate.now().toString();
    for (JSONObject o : offices()) {
      if (o.optBoolean("paused")) continue;
      String name = o.optString("name");
      long ends = ends(o);
      if (ends > 0 && ends - now < 3 * Plan.DAY && !o.optString("paidSaid").equals(today)) {
        store.edit(d -> o.put("paidSaid", today));
        Call.tell(app, "paid" + o.optString("id"), "The proxy of " + name + (ends < now ? " is not paid any more" : " ends on " + Paper.day(ends)), "Pay it in time, then write the new day under Internet. When it stops, this creator waits.");
      }
      int quiet = quietFor(o, now);
      if (quiet > 0 && !o.optString("quietSaid").equals(today)) {
        store.edit(d -> o.put("quietSaid", today));
        Call.tell(app, "quiet" + o.optString("id"), name + " has no confirmed post for " + quiet + " days", "Open " + name + " in MultiFace and look what it waits for.");
      }
    }
    weekly(now);
  }

  /** On Sunday the report of each creator goes to Telegram, ready to be passed on. */
  private void weekly(long now) {
    java.time.LocalDateTime t = java.time.LocalDateTime.now();
    String week = java.time.LocalDate.now().toString();
    if (!gram.own() || store.setting("gramWeek").equals("0") || wire.get("week").equals(week) || !testing() && (t.getDayOfWeek() != java.time.DayOfWeek.SUNDAY || t.getHour() < 10)) return;
    if (testing() && !store.setting("gramWeek").equals("now")) return;
    wire.put("week", week);
    for (JSONObject o : offices()) {
      List<JSONObject> did = posts.since(o.optString("id"), now - 7 * Plan.DAY);
      if (did.isEmpty()) continue;
      Paper p = new Paper(o, did, face(o), 7);
      String words = o.optString("name") + ", the last 7 days: " + did.size() + (did.size() == 1 ? " post" : " posts");
      String name = "MultiFace-" + o.optString("name").replaceAll("[^\\p{L}\\p{N}]+", "-") + "-" + week + ".png";
      new Thread(() -> {
        try {
          gram.parcel(name, p.bytes(app), words);
        } catch (IOException | RuntimeException e) {
          android.util.Log.w("MultiFaceSave", "weekly", e);
        }
      }).start();
    }
  }

  // ------------------------------------------------------- the locked backup

  boolean vaulted() {
    return !app.getSharedPreferences("copy", 0).getString("vault", "").isEmpty();
  }

  void vaultKey(String password) {
    try {
      app.getSharedPreferences("copy", 0).edit().putString("vault", Store.seal(password)).commit();
    } catch (Exception e) {
      android.util.Log.w("MultiFaceSave", "vault", e);
    }
  }

  private boolean vaulting;
  private long vaultTried;

  /** Telegram has this file now. */
  void vaultSent(String name) {
    app.getSharedPreferences("copy", 0).edit().putLong("sentAt", System.currentTimeMillis()).putString("sentName", name).apply();
    Call.untell(app, "vaultsent");
  }

  /** Everything into one file that only the password opens. Each one has a number of its own. */
  void vault(java.util.function.Consumer<Boolean> done) {
    if (vaulting) return;
    vaulting = true;
    android.content.SharedPreferences kept = app.getSharedPreferences("copy", 0);
    int no = kept.getInt("vaultNo", 0) + 1;
    kept.edit().putInt("vaultNo", no).commit();
    String name = String.format(java.util.Locale.ENGLISH, "MultiFace-%04d-", no) + new java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.ENGLISH).format(new java.util.Date()) + ".mfb";
    int accounts = 0;
    for (JSONObject o : offices()) for (String to : PLACES) if (o.optJSONObject("signed") != null && o.optJSONObject("signed").optBoolean(to)) accounts++;
    String words = "🔒 Backup " + no + ", " + new java.text.SimpleDateFormat("d MMM yyyy, h:mm a", java.util.Locale.ENGLISH).format(new java.util.Date()) + "\n" + offices().size() + " creators, " + accounts + " accounts, " + register.count(Register.SHARED) + " posts on record.\nOn a new phone: MultiFace, Restore, this file, your password.";
    Vault.gather(engine, all -> new Thread(() -> {
      long size = -1;
      try {
        if (all != null) {
          byte[] b = Vault.lock(all.toString().getBytes(StandardCharsets.UTF_8), Store.open(kept.getString("vault", "")).toCharArray());
          size = Vault.write(app, name, b);
          if (gram.own() && !store.setting("gramVault").equals("0")) gram.parcel(name, b, words);
        }
      } catch (Exception e) {
        android.util.Log.w("MultiFaceSave", "vault", e);
      }
      long n = size;
      new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
        vaulting = false;
        if (n > 0) app.getSharedPreferences("copy", 0).edit().putLong("vaultAt", System.currentTimeMillis()).putLong("vaultSize", n).apply();
        else Call.tell(app, "vault", "The backup was not saved", "Look at the free space of the phone, then save it once by hand.");
        done.accept(n > 0);
      });
    }).start());
  }

  /** Every day: after three at night when nothing is posted, else at any hour as soon as a day is over. */
  private void nightly(long now) {
    android.content.SharedPreferences p = app.getSharedPreferences("copy", 0);
    if (gram.holds() && now - p.getLong("vaultAt", now) > 26 * HOUR) Call.tell(app, "vaultsent", "The backup did not reach Telegram yet", "It is tried again and again by itself. The file also lies on this phone, in Downloads, MultiFace.");
    if (vaulting || !vaulted() || store.setting("nightly").equals("0") || offices().isEmpty() || now - vaultTried < HOUR) return;
    int hour = java.time.LocalTime.now().getHour();
    long old = now - p.getLong("vaultAt", 0);
    if (old < 20 * HOUR || old < 25 * HOUR && (hour < 3 || hour > 6 || !rounds.runs.isEmpty())) return;
    vaultTried = now;
    vault(ok -> {});
  }

  /** The name of another office that uses this proxy or its address, "" when nobody does. */
  String sameLine(Proxy p, String ip, String office) {
    JSONObject me = office(office);
    for (JSONObject o : offices()) {
      if (o.optString("id").equals(office) || me != null && Rounds.group(me).equals(Rounds.group(o))) continue;
      JSONObject r = o.optJSONObject("room");
      if (r == null || !r.optString("net").equals("proxy")) continue;
      Proxy x = Proxy.open(r.optString("proxy"));
      if (x != null && x.line().equals(p.line()) || !ip.isEmpty() && ip.equals(r.optString("ip"))) return o.optString("name");
    }
    return "";
  }

  // ------------------------------------------------------ what a member decides

  private static final Set<String> SMALL = Set.of("inDay", "when", "off", "order", "page", "kids", "tail", "auto", "name", "warmed", "mail", "names", "take", "pics", "lang", "paused", "paidTo", "twin", "kind", "age");

  void patch(String id, JSONObject with) throws JSONException {
    JSONObject o = office(id);
    if (o == null) return;
    store.edit(d -> {
      for (java.util.Iterator<String> i = with.keys(); i.hasNext(); ) {
        String k = i.next();
        if (SMALL.contains(k)) o.put(k, with.get(k));
      }
      if (with.has("page") || with.has("kids")) o.remove("wrong");
      if (with.has("paused") && !with.optBoolean("paused")) o.put("resumed", System.currentTimeMillis());
      if (with.has("paidTo")) o.remove("paidSaid");
      // Called new from now on: its slow days begin now.
      if (with.optString("age").equals("new")) o.put("since", System.currentTimeMillis());
    });
    // Pictures stand on another page of the profile: it is read now, not in some hours.
    if (with.has("take")) wanted.addAll(strings(o, "sources"));
    if (with.has("page") && kind(key(id, "fb")).equals("page")) release(id, "fb");
    rounds.write();
  }

  /** Takes a site out of the office or back in. What was posted there stays noted, and its sign-in stays in the profile. */
  void site(String id, String to, boolean on) {
    JSONObject o = office(id);
    if (o == null || !List.of(PLACES).contains(to)) return;
    store.edit(d -> {
      JSONObject g = Store.map(o, "gone");
      if (on) {
        g.remove(to);
        if (o.optString(to).isEmpty()) o.put(to, o.optString(to + "Was"));
        o.remove(to + "Was");
      } else {
        g.put(to, true);
        if (!o.optString(to).isEmpty()) o.put(to + "Was", o.optString(to));
        o.put(to, "");
      }
      JSONArray force = Store.list(d, "force");
      for (int i = force.length() - 1; i >= 0; i--) if (force.getJSONObject(i).optString("office").equals(id) && force.getJSONObject(i).optString("to").equals(to)) force.remove(i);
    });
    release(id, to);
    rounds.write();
    if (Rounds.any(o) || on) rounds.look();
    tick();
  }

  /** The office starts: a new account grows for three weeks, one that was used for long rests three days. */
  void begin(String id, String age) {
    JSONObject o = office(id);
    if (o == null) return;
    store.edit(d -> o.put("age", age.equals("long") ? "long" : "new").put("since", System.currentTimeMillis()).put("auto", true));
  }

  /** Signs the office out everywhere and empties its profile; the office itself stays. */
  void empty(String id) {
    JSONObject o = office(id);
    if (o == null) return;
    rounds.stop(Rounds.group(o));
    rounds.wipe(id);
  }

  /** Keeps an office; the answer is "", "past" or what is missing. One app belongs to one office only. */
  String save(JSONObject o) throws JSONException {
    if (o.optString("name").isEmpty()) return "Write a name.";
    o.remove("fbNow");
    for (String to : PLACES) o.remove(to + "Now");
    for (String k : new String[] {"day", "face", "downFor"}) o.remove(k);
    if (!o.optString("fb").isEmpty() && !Rounds.in(o, "fb") && o.optString("page").isEmpty()) return "Write the Page name, exactly as Facebook writes it.";
    if (!o.optString("yt").isEmpty() && o.optString("kids").isEmpty()) return "Choose if the videos are made for kids.";
    for (JSONObject x : offices()) {
      if (x.optString("id").equals(o.optString("id"))) continue;
      for (String to : PLACES) if (!o.optString(to).isEmpty() && !Rounds.in(o, to) && x.optString(to).equals(o.optString(to))) return "This app already belongs to " + x.optString("name") + ".";
    }
    JSONObject was = office(o.optString("id"));
    List<String> fresh = new ArrayList<>();
    List<String> known = new ArrayList<>();
    for (String s : strings(o, "sources")) if (was == null || !has(was, s)) {
      if (past().has(s)) known.add(s);
      // What a client puts into a folder is meant to be posted.
      else if (!Drive.is(s)) fresh.add(s);
    }
    String again = o.optString("again");
    if (!known.isEmpty() && again.isEmpty()) return "past";
    o.remove("again");
    if (was == null) o.put("id", "o" + Long.toString(System.currentTimeMillis(), 36));
    else for (String k : new String[] {"before", "full", "link", "sure", "wrong", "signed", "did", "since", "later", "down", "downWhy", "parent", "didPics", "gone", "fbWas", "ytWas", "ttWas", "mail", "names", "take", "pics", "lang", "kind", "age", "twin", "twinBad", "twinWhy", "twinNext", "paused", "resumed", "paidTo", "paidSaid", "quietSaid"}) if (was.has(k)) o.put(k, was.get(k));
    // The screen never sees the proxy, so it can only be kept or given anew.
    JSONObject room = o.optJSONObject("room");
    JSONObject had = was == null ? null : was.optJSONObject("room");
    if (room != null && room.optString("net").equals("proxy") && room.optString("proxy").isEmpty() && had != null) o.put("room", had);
    if (was == null) o.put("since", System.currentTimeMillis());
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
    rounds.write();
    if (Rounds.any(o)) o.remove("later");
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
      int[] n = new int[3];
      JSONArray marks = list(p, "marks");
      for (int i = 0; i < marks.length(); i++) {
        JSONArray m = marks.getJSONArray(i);
        if (m.getString(2).matches("shared|look")) n[List.of(PLACES).indexOf(m.getString(1))]++;
      }
      out.put(new JSONObject().put("source", s).put("fb", n[0]).put("yt", n[1]).put("tt", n[2]));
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
      if (s.optBoolean("in")) rounds.stop(Rounds.group(o));
      else if (Poster.me != null) Poster.me.stop();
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
      for (String k : new String[] {"places", "pace", "top"}) {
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
    if (whole) for (String t : new String[] {key(id, "fb"), key(id, "yt"), key(id, "tt"), "stock" + id, "net" + id}) Call.untell(app, t);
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
    if (o.has("room") || o.has("parent")) rounds.wipe(id);
    talk.forget(id);
    rounds.write();
    for (JSONObject x : new ArrayList<>(offices())) if (x.optString("parent").equals(id)) dropOffice(x.optString("id"));
  }

  /** The member wants to mark the old posts: the profile is read next. */
  void want(String source) {
    if (testing() || engine.feed.items(source).length() == 0 || System.currentTimeMillis() - engine.feed.of(source).optLong("deep") > HOUR) wanted.add(source);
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
    if (o == null || e == null || o.optString(to).isEmpty()) return "Sign this creator in first.";
    if (pictures(e) && !(to.equals("fb") && Rounds.in(o, to))) return "Pictures go to Facebook, signed in inside this app.";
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
    {
      for (JSONObject s : all(d(), "sends")) {
        if (s.optString("state").equals("running") && s.optString("entry").equals(entry) && s.optString("office").equals(office) && s.optString("to").equals(to)) return "It is being posted right now.";
      }
    }
    String mark = Register.key(e.optString("post"), office, to);
    if (register.has(mark) && !again) return "again";
    store.edit(d -> {
      Store.list(d, "force").put(new JSONObject().put("entry", entry).put("office", office).put("to", to));
      Store.map(d, "pace").remove(mark);
    });
    tick();
    return "";
  }

  void top(String entry, String office) {
    JSONObject e = store.entry(entry);
    if (e == null) return;
    store.edit(d -> Store.map(d, "top").put(e.optString("post") + "|" + office, System.currentTimeMillis() / 1000));
  }

  /** skip, old (the team posted it) or open, for all places of the office. */
  void mark(String post, String office, String state) {
    for (String to : PLACES) {
      Register.Mark m = register.get(Register.key(post, office, to));
      boolean mine = m == null || m.state().equals(Register.SKIP) || m.state().equals(Register.OLD);
      if (mine) register.put(Register.key(post, office, to), state);
      rested(Register.key(post, office, to));
    }
  }

  /** After a site refused a video: it goes once more, on the member's word. */
  void retry(String post, String office, String to) {
    rested(Register.key(post, office, to));
    Call.untell(app, "refused" + Register.key(post, office, to));
    place(key(office, to), p -> p.put("wait", 0));
  }

  /** The answer to "did this one go out?". */
  void look(int no, boolean yes) {
    look(no, send(no), yes);
  }

  void look(int no, JSONObject s, boolean yes) {
    String mark = Register.key(s.optString("post"), s.optString("office"), s.optString("to"));
    register.put(mark, yes ? Register.SHARED : Register.OPEN);
    change(no, x -> x.put("state", yes ? "shared" : "failed").put("text", yes ? "" : "It was not there").put("quiet", true));
    if (!yes) {
      store.edit(d -> Store.map(d, "top").put(s.optString("post") + "|" + s.optString("office"), System.currentTimeMillis() / 1000));
      place(key(s.optString("office"), s.optString("to")), p -> p.put("next", System.currentTimeMillis()).put("last", 0));
    }
    engine.changed();
    tick();
  }

  /** The day in a few lines, for the evening. */
  String today() {
    long now = System.currentTimeMillis();
    long today = Plan.day(now);
    Map<String, int[]> by = new java.util.LinkedHashMap<>();
    int all = 0, wait = 0, bad = 0;
    for (Object[] l : posts.counts(list(d(), "log"), now - 2 * Plan.DAY)) {
      if (Plan.day((Long) l[0]) != today) continue;
      JSONObject o = office((String) l[1]);
      int to = List.of(PLACES).indexOf((String) l[2]);
      if (o == null || to < 0) continue;
      by.computeIfAbsent(o.optString("name"), k -> new int[PLACES.length])[to]++;
      all++;
    }
    for (JSONObject p : posts.all()) {
      if (Plan.day(p.optLong("at")) != today) continue;
      if (p.optString("stand").equals("checking")) wait++;
      else if (Posts.WORD.containsKey(p.optString("stand"))) bad++;
    }
    StringBuilder t = new StringBuilder("📊 Today: ").append(all).append(all == 1 ? " post" : " posts").append(" confirmed");
    if (wait > 0) t.append(", ").append(wait).append(" still checked");
    if (bad > 0) t.append(", ").append(bad).append(" not posted or not public");
    for (Map.Entry<String, int[]> e : by.entrySet()) {
      t.append("\n").append(e.getKey()).append(": ");
      List<String> parts = new ArrayList<>();
      for (int i = 0; i < PLACES.length; i++) if (e.getValue()[i] > 0) parts.add(NAME.get(PLACES[i]) + " " + e.getValue()[i]);
      t.append(String.join(", ", parts));
    }
    return t.toString();
  }

  void release(String office, String to) {
    place(key(office, to), p -> p.put("kind", "").put("hold", "").put("fails", 0).put("wait", 0).put("next", System.currentTimeMillis()));
    Call.untell(app, key(office, to));
  }

  void releaseAll() {
    store.edit(d -> d.put("brake", 0));
    for (JSONObject o : offices()) if (place(key(o.optString("id"), "fb")).optString("kind").equals("login")) release(o.optString("id"), "fb");
    Call.untell(app, "brake");
  }

  void opened(String entry, String office, String to) {
    JSONObject e = store.entry(entry);
    if (e != null) register.put(Register.key(e.optString("post"), office, to), Register.OLD);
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
    for (Plan.Slot s : slots(System.currentTimeMillis(), 700)) if (s.video().equals(id)) when.putIfAbsent(s.key(), s.at());
    for (JSONObject o : offices()) {
      for (String to : PLACES) {
        if (o.optString(to).isEmpty() || pictures(e) && !(to.equals("fb") && Rounds.in(o, to))) continue;
        String k = key(o.optString("id"), to);
        String mark = Register.key(e.optString("post"), o.optString("id"), to);
        Register.Mark m = register.get(mark);
        boolean forced = false;
        for (JSONObject f : all(d(), "force")) forced |= f.optString("entry").equals(id) && key(f.optString("office"), f.optString("to")).equals(k);
        places.put(new JSONObject().put("office", o.optString("id")).put("name", o.optString("name")).put("to", to).put("own", has(o, e.optString("account")))
            .put("state", m == null ? "" : m.state()).put("at", m == null ? 0 : m.at()).put("when", when.getOrDefault(k, 0L)).put("forced", forced)
            .put("rest", pace(mark) == null ? JSONObject.NULL : pace(mark)));
      }
    }
    return v.put("places", places);
  }

  private List<Plan.Slot> slots(long now, int max) {
    List<Plan.Place> places = places(now);
    if (!on()) return List.of();
    long from = now;
    for (JSONObject s : all(d(), "sends")) if (s.optString("state").equals("running") && !s.optBoolean("in")) from = Math.max(from, s.optLong("at") + takes(s.optString("to")));
    List<Plan.Slot> all = new ArrayList<>(places.isEmpty() ? List.of() : Plan.forecast(places, Math.max(from, d().optLong("rest")), d().optLong("lastAt"), max));
    all.addAll(rounds.slots(Math.max(now, d().optLong("rest")), Math.min(max, 60)));
    all.sort((a, b) -> Long.compare(a.at(), b.at()));
    return all;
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
      if (store.pausedUntil(Testers.key(Feed.site(source), engine.testers.reader(source))) > System.currentTimeMillis()) error = "pause";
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

  /** Offices that still post through apps of their own, for which the helper is needed. */
  int olds() {
    int n = 0;
    for (JSONObject o : offices()) for (String to : PLACES) if (!o.optString(to).isEmpty() && !Rounds.in(o, to)) n++;
    return n;
  }

  /** Two short lines for the lasting notice. */
  String[] state() {
    long now = System.currentTimeMillis();
    int n = rounds.runs.size() + (Poster.me != null && Poster.me.busy() ? 1 : 0);
    if (!on()) return new String[] {"MultiFace", engine.busy() ? "Saving a video" : "Autopilot is off"};
    if (app.getSharedPreferences("auto", 0).getBoolean("paused", false)) return new String[] {"MultiFace is paused", "Everything keeps its place"};
    if (!online()) return new String[] {"MultiFace waits", "No internet. It goes on by itself."};
    if (n > 0) return new String[] {"MultiFace is posting", n == 1 ? "1 creator" : n + " creators at the same time"};
    List<Plan.Slot> next = slots(now, 1);
    return new String[] {"MultiFace is at work", next.isEmpty() ? offices().size() + " creators" : "Next video at " + new java.text.SimpleDateFormat("h:mm a", java.util.Locale.ENGLISH).format(new java.util.Date(next.get(0).at()))};
  }

  /** The phone was switched on again: how long it was off, for the page about it. */
  void woke() {
    long off = app.getSharedPreferences("auto", 0).getLong("alive", 0);
    long now = System.currentTimeMillis();
    if (off == 0 || !on()) return;
    store.edit(d -> d.put("boot", new JSONObject().put("off", off).put("on", now - android.os.SystemClock.elapsedRealtime()).put("ready", now)));
    note("The phone started again", "MultiFace went on by itself.");
  }

  void view(JSONObject v) throws JSONException {
    long now = System.currentTimeMillis();
    JSONObject d = d();
    List<Plan.Place> places = places(now);
    Map<String, Plan.Place> of = new HashMap<>();
    for (Plan.Place p : places) of.put(p.key, p);
    int[] plan = new int[PLACES.length];
    double load = 0;
    long today = Plan.day(now);
    Map<String, Integer> did = new HashMap<>();
    // Only what stands there for everybody is counted.
    List<Object[]> log = posts.counts(list(d, "log"), now - 9 * Plan.DAY);
    for (Object[] l : log) if (Plan.day((Long) l[0]) == today) did.merge(key((String) l[1], (String) l[2]), 1, Integer::sum);
    List<Plan.Slot> slots = slots(now, 240);
    Map<String, Long> first = new HashMap<>();
    Map<String, Plan.Slot> soon = new HashMap<>();
    int coming = 0;
    for (Plan.Slot s : slots) {
      first.putIfAbsent(s.key(), s.at());
      soon.putIfAbsent(s.key().substring(0, s.key().indexOf('|')), s);
      if (s.at() - now < Plan.DAY) coming++;
    }
    int went = 0;
    for (Object[] l : log) if (now - (Long) l[0] < Plan.DAY) went++;
    v.put("span", new JSONArray().put(went).put(coming));
    JSONArray offices = new JSONArray();
    for (JSONObject o : offices()) {
      JSONObject x = new JSONObject(o.toString());
      long recent = 0;
      for (int i = 0; i < PLACES.length; i++) {
        String to = PLACES[i];
        if (o.optString(to).isEmpty()) continue;
        String k = key(o.optString("id"), to);
        JSONObject p = place(k);
        Plan.Place q = of.get(k);
        long[] before = posts.last(o.optString("id"), to);
        if (!Rounds.in(o, to)) for (Object[] l : log) if (l[1].equals(o.optString("id")) && l[2].equals(to)) before = new long[] {Math.max(before[0], (Long) l[0]), 1};
        x.put(to + "Now", new JSONObject().put("done", did.getOrDefault(k, 0)).put("hold", p.optString("hold")).put("kind", p.optString("kind"))
            .put("in", Rounds.in(o, to)).put("left", q == null ? line(o, to).size() : q.line.size()).put("next", first.getOrDefault(k, -1L)).put("last", before[0]).put("sure", before[1] == 1).put("trial", others(o, to, now)));
        recent = Math.max(recent, before[0]);
        if (q == null && !Rounds.in(o, to)) continue;
        plan[i] += per(o, to);
        load += per(o, to) * takes(to);
      }
      double days = cover(o, places);
      if (takes(o, true) && Rounds.in(o, "fb")) x.put("picsLeft", count(line(o, "fb"), true));
      if (Rounds.any(o) || o.has("room")) x.put("day", rounds.day(o, now));
      JSONObject own = x.optJSONObject("room");
      if (own != null) own.remove("proxy");
      x.put("quiet", quietFor(o, now)).put("last", recent);
      Plan.Slot next = soon.get(o.optString("id"));
      x.put("next", next == null ? 0 : next.at()).put("nextId", next == null ? "" : next.video());
      offices.put(x.put("days", days < 0 ? 0 : Math.min(DAYS, days)).put("face", !face(o).isEmpty()).put("since", o.optLong("since")));
    }
    v.put("offices", offices);
    v.put("gap", Plan.gap(places, now)).put("why", why);

    // The line: one row for each post, and the strip of today with what is done and what comes.
    JSONArray line = new JSONArray();
    for (JSONObject f : all(d, "force")) row(line, f.optString("entry"), key(f.optString("office"), f.optString("to")), 0, "Wanted now", now);
    for (Plan.Slot s : slots) if (line.length() < 200) row(line, s.video(), s.key(), s.at(), "", now);
    v.put("line", line);
    JSONArray strip = new JSONArray();
    for (JSONObject s : all(d, "sends")) {
      if (Plan.day(s.optLong("at")) != today || s.optBoolean("quiet") && !s.optString("state").equals("shared")) continue;
      strip.put(new JSONObject().put("no", s.optInt("no")).put("t", s.optLong("at")).put("to", s.optString("to")).put("office", s.optString("office")).put("title", s.optString("title")).put("id", s.optString("entry")).put("state", s.optString("state")).put("text", s.optString("text")));
    }
    long midnight = Plan.tomorrow(now);
    for (Plan.Slot s : slots) {
      if (s.at() >= midnight) break;
      JSONObject e = store.entry(s.video());
      int bar = s.key().indexOf('|');
      strip.put(new JSONObject().put("t", s.at()).put("to", s.key().substring(bar + 1)).put("office", s.key().substring(0, bar)).put("title", list(e, "titles").optString(0)).put("id", s.video()).put("state", "next").put("fresh", young(e, now)));
    }
    v.put("strip", strip);
    JSONArray notes = new JSONArray();
    JSONArray all = list(d, "notes");
    for (int i = all.length() - 1; i >= 0; i--) if (now - all.optJSONArray(i).optLong(0) < Plan.DAY) notes.put(all.optJSONArray(i));
    v.put("notes", notes);
    v.put("maybe", d.has("maybe") ? new JSONObject().put("at", d.optLong("maybeAt")).put("posts", maybes()) : JSONObject.NULL);
    v.put("full", full());
    v.put("between", new JSONArray(between())).put("restored", d.optJSONObject("restored") == null ? JSONObject.NULL : d.optJSONObject("restored"));

    JSONArray done = new JSONArray();
    List<JSONObject> sends = all(d, "sends");
    JSONObject running = null;
    for (int i = sends.size() - 1; i >= 0; i--) {
      JSONObject s = sends.get(i);
      if (s.optString("state").equals("running")) running = s.optBoolean("in") ? running : s;
      else if (!s.optBoolean("quiet") || s.optString("state").equals("shared")) {
        if (done.length() < 100) done.put(s);
      }
    }
    v.put("done", done);
    rounds.view(v, now);
    posts.view(v);
    v.put("talk", talk.view());
    v.put("sheet", sheet.view()).put("gram", gram.view());
    // A short look into a list also stands on Home, with its office.
    Errands.Errand e0 = errands.now;
    v.put("errand", e0 == null ? JSONObject.NULL : new JSONObject().put("office", e0.office).put("to", e0.to).put("kind", e0.kind).put("n", errands.waiting()));
    v.put("boot", d.optJSONObject("boot") == null ? JSONObject.NULL : d.optJSONObject("boot"));
    v.put("people", engine.feed.people());
    v.put("now", running == null ? JSONObject.NULL : new JSONObject(running.toString()).put("text", live));
    v.put("reading", engine.feed.now());
    v.put("importing", engine.waiting());

    JSONArray aside = new JSONArray();
    for (JSONObject e : entries()) {
      for (JSONObject o : offices()) {
        if (!has(o, e.optString("account"))) continue;
        boolean open = false;
        JSONObject broke = null;
        String at = "";
        for (String to : PLACES) {
          if (o.optString(to).isEmpty() || pictures(e) && !(to.equals("fb") && Rounds.in(o, to)) || done(o, to, e.optString("post"))) continue;
          open = true;
          String mark = Register.key(e.optString("post"), o.optString("id"), to);
          if (rests(mark, now)) {
            broke = pace(mark);
            at = to;
          }
        }
        String why = !open ? "" : e.optBoolean("unsure") ? "Its account is checked again" : broke != null ? NAME.get(at) + ": " + broke.optString("why") : e.optBoolean("lost") ? "Add its file once more" : missing(e).contains("title") && !e.optString("ai").isEmpty() ? "Needs a title" : "";
        if (!why.isEmpty() && aside.length() < 50) aside.put(new JSONObject().put("id", e.optString("id")).put("post", e.optString("post")).put("office", o.optString("id")).put("to", at).put("why", why).put("ask", broke != null && broke.optBoolean("ask")).put("lost", e.optBoolean("lost")).put("next", broke == null || broke.optBoolean("ask") ? 0 : broke.optLong("until")));
      }
    }
    v.put("aside", aside).put("twins", twins.view());
    v.put("power", new JSONArray().put(battery()[0]).put(battery()[1])).put("count", inLine());

    int[] week = new int[7];
    for (Object[] l : log) if (today - Plan.day((Long) l[0]) < 7) week[(int) (6 - (today - Plan.day((Long) l[0])))]++;
    JSONArray days = new JSONArray();
    for (int x : week) days.put(x);
    v.put("week", days).put("vault", new JSONObject().put("set", vaulted()));
    int[][] n = new int[3][PLACES.length];
    for (Object[] l : log) {
      long ago = today - Plan.day((Long) l[0]);
      int to = List.of(PLACES).indexOf((String) l[2]);
      if (to < 0 || ago > 7) continue;
      if (ago == 0) n[0][to]++;
      if (ago == 1) n[1][to]++;
      if (ago < 7) n[2][to]++;
    }
    JSONArray stats = new JSONArray();
    for (int[] x : n) stats.put(new JSONArray().put(x[0]).put(x[1]).put(x[2]));
    v.put("stats", stats).put("plan", new JSONArray().put(plan[0]).put(plan[1]).put(plan[2]));
    v.put("load", Math.round(load / (24 * HOUR * 0.75) * 100));
    v.put("auto", on()).put("helper", Poster.me != null).put("paused", app.getSharedPreferences("auto", 0).getBoolean("paused", false));
    v.put("olds", olds()).put("online", online()).put("brake", d.optLong("brake") > 0).put("rest", d.optLong("rest") > now ? d.optLong("rest") : 0);
    v.put("stopped", Store.map(d, "stopped"));
    long bytes = 0;
    for (JSONObject e : entries()) bytes += e.optLong("bytes");
    v.put("space", new JSONArray().put(bytes).put(app.getFilesDir().getUsableSpace()));
  }

  private void row(JSONArray line, String entry, String key, long at, String why, long now) throws JSONException {
    int bar = key.indexOf('|');
    JSONObject e = store.entry(entry);
    if (e != null) line.put(new JSONObject().put("id", entry).put("office", key.substring(0, bar)).put("to", key.substring(bar + 1)).put("at", at).put("why", !why.isEmpty() ? why : young(e, now) ? "New" : "Backup"));
  }

  /** The posts that nobody is sure about after a move, with the office's name. */
  private JSONArray maybes() throws JSONException {
    JSONArray out = new JSONArray();
    JSONArray m = list(d(), "maybe");
    for (int i = 0; i < m.length(); i++) {
      JSONArray x = m.getJSONArray(i);
      int bar = x.getString(1).indexOf('|');
      out.put(new JSONObject().put("office", x.getString(1).substring(0, bar)).put("to", x.getString(1).substring(bar + 1)).put("at", x.getLong(2)));
    }
    return out;
  }
}
