package com.naimat.multiface.save;

import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The comments of all offices in one list. They are read some times a day and after
 * a post; an answer is always written or chosen by a member and goes out from the
 * office's own account.
 */
final class Talk {
  private static final long HOUR = 3600_000L;
  static final Pattern SPAM = Pattern.compile("(?i)https?://|\\bwww\\.|t\\.me/|\\b(?:whats ?app|telegram|crypto|bitcoin|forex|onlyfans|promote (?:it|this)? ?on|dm (?:me|us)|check my|sub4sub|follow back|follow me|earn \\$|investment)\\b|(.)\\1{14,}");
  /** Words and signs that nobody wants a heart on; rather one heart too few than one on an insult. */
  static final Pattern BAD = Pattern.compile("(?iu)\\b(?:hate|hated|stupid|ugly|idiots?|dumb|trash|garbage|fake|scam(?:mer)?|fraud|shame(?:ful)?|disgusting|worst|kill|die|dead|fuck\\w*|shit\\w*|bitch\\w*|ass(?:hole)?|sucks?|cringe|gross|liar|lies|loser|racist|nazi|whore|slut|sexy|nudes?|boobs?|horny|stolen|steal|thief|unfollow|boring|awful|terrible|hässlich|dumm|scheiß\\w*|scheiss\\w*|hass\\w*|betrug|betrüger|eklig|peinlich|schrott|müll|idiota|mierda|puta|odio|estafa|asco|feo|fea|basura|horrible|merde|nul|moche|haine|arnaque|honte|kutt[ae]|haram\\w*|bakwas|ghatiya|bewakoof|jhoot\\w*)\\b|[🤮💩🖕😡🤬👎🤢😠]");
  /** At most so many hearts for one account in a day, and in one visit. */
  private static final int HEARTS = 30, AT_ONCE = 6;
  private static final Map<String, String> PAGE = Map.of("yt", "/comments/inbox", "fb", "/professional_dashboard/comments_manager/", "tt", "/tiktokstudio/comment");
  private final Pilot pilot;
  private final Store store;
  private final AtomicFile file;
  private JSONObject data;

  Talk(Pilot pilot, Store store, android.content.Context app) {
    this.pilot = pilot;
    this.store = store;
    file = new AtomicFile(new File(app.getFilesDir(), "talk.json"));
    try {
      data = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
    } catch (IOException | JSONException e) {
      data = new JSONObject();
    }
    for (JSONObject c : all()) if (c.optString("state").matches("sending|queued")) put(c, "state", c.optString("state").equals("queued") ? "failed" : "look", "why", c.optString("state").equals("queued") ? "The app was closed before it was sent" : "The app was closed while it was sent");
  }

  private List<JSONObject> all() {
    List<JSONObject> out = new ArrayList<>();
    JSONArray a = data.optJSONArray("all");
    for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
    return out;
  }

  private static void put(JSONObject c, Object... more) {
    try {
      for (int i = 0; i + 1 < more.length; i += 2) c.put(String.valueOf(more[i]), more[i + 1]);
    } catch (JSONException e) {
      // Plain words always go in.
    }
  }

  private void save() {
    FileOutputStream o = null;
    try {
      o = file.startWrite();
      o.write(data.toString().getBytes(StandardCharsets.UTF_8));
      file.finishWrite(o);
    } catch (IOException e) {
      if (o != null) file.failWrite(o);
    }
  }

  private static JSONObject map(JSONObject in, String name) {
    JSONObject m = in.optJSONObject(name);
    if (m == null) put(in, name, m = new JSONObject());
    return m;
  }

  private JSONObject by(String id) {
    for (JSONObject c : all()) if (c.optString("id").equals(id)) return c;
    return null;
  }

  // ------------------------------------------------------------- the reading

  /** The accounts whose comments can be read. */
  private boolean reads(JSONObject o, String to) {
    JSONObject g = o.optJSONObject("signed");
    return Rounds.in(o, to) && !Rounds.gone(o, to) && g != null && g.optBoolean(to) && !pilot.kind(o.optString("id") + "|" + to).matches("login|check");
  }

  void step(long now) {
    if (store.setting("talk").equals("0")) return;
    JSONObject at = map(data, "at");
    JSONObject soon = map(data, "soon");
    for (JSONObject o : pilot.offices()) {
      if (o.optBoolean("paused")) continue;
      for (String to : Sites.ALL) {
        String k = o.optString("id") + "|" + to;
        if (!reads(o, to) || pilot.errands.has(o.optString("id"), to, "talk")) continue;
        boolean due = now - at.optLong(k) > 6 * HOUR || soon.optLong(k) > 0 && soon.optLong(k) < now;
        if (due) read(o.optString("id"), to, false);
      }
    }
  }

  /** The first comments come soon after a post. */
  void soon(String office, String to) {
    put(map(data, "soon"), office + "|" + to, System.currentTimeMillis() + (Net.check ? 5000 : 45 * 60_000L));
  }

  private void read(String office, String to, boolean hurry) {
    String k = office + "|" + to;
    put(map(data, "at"), k, System.currentTimeMillis());
    map(data, "soon").remove(k);
    pilot.errands.add(office, to, "talk", new JSONObject(), hurry, r -> took(office, to, r), PAGE.get(to));
  }

  /** All of them now, on a member's word. */
  int refresh(String only) {
    int n = 0;
    for (JSONObject o : pilot.offices()) {
      for (String to : Sites.ALL) {
        if (!only.isEmpty() && !only.equals(o.optString("id")) || !reads(o, to) || pilot.errands.has(o.optString("id"), to, "talk")) continue;
        read(o.optString("id"), to, true);
        n++;
      }
    }
    pilot.tick();
    return n;
  }

  private void took(String office, String to, JSONObject r) {
    String k = office + "|" + to;
    JSONObject o = pilot.office(office);
    if (o == null) return;
    boolean ok = r.optString("state").equals("ok");
    put(map(data, "said"), k, ok ? "" : r.optString("text", "It could not be read"));
    if (r.optString("state").equals("proxy") || r.optString("state").equals("net")) put(map(data, "at"), k, System.currentTimeMillis() - 5 * HOUR);
    JSONArray got = r.optJSONArray("all");
    List<JSONObject> list = all();
    Map<String, JSONObject> known = new HashMap<>();
    for (JSONObject c : list) known.put(c.optString("id"), c);
    String me = Posts.plain((o.optJSONObject("names") == null ? "" : o.optJSONObject("names").optString(to)));
    String page = to.equals("fb") ? Posts.plain(o.optString("page")) : "";
    long now = System.currentTimeMillis();
    int fresh = 0;
    for (int i = 0; ok && got != null && i < got.length(); i++) {
      JSONObject c = got.optJSONObject(i);
      String who = c.optString("who").trim();
      String text = c.optString("text").trim();
      // The office's own answers stand in the same list.
      if (text.isEmpty() || !me.isEmpty() && Posts.plain(who).equals(me) || !page.isEmpty() && Posts.plain(who).equals(page)) continue;
      String id = Integer.toHexString((k + "|" + who + "|" + text).hashCode()) + Integer.toHexString((text + who).hashCode());
      JSONArray tips = c.optJSONArray("tips") == null ? new JSONArray() : c.optJSONArray("tips");
      JSONObject was = known.get(id);
      // Read before with its end cut off: the same one, whole now.
      if (was == null) for (JSONObject x : list) {
        String cut = x.optString("text").replaceFirst("(…|\\.\\.\\.)?\\s*((?i)read more)?$", "").trim();
        if (cut.length() > 30 && cut.length() < x.optString("text").length() && x.optString("office").equals(office) && x.optString("to").equals(to) && x.optString("who").equals(who) && text.startsWith(cut)) {
          put(was = x, "text", text);
          break;
        }
      }
      if (was != null) {
        put(was, "when", c.optString("when"), "read", now);
        if (tips.length() > 0) put(was, "tips", tips);
        continue;
      }
      JSONObject n = new JSONObject();
      put(n, "id", id, "office", office, "to", to, "who", who, "text", text, "when", c.optString("when"), "video", c.optString("video"), "link", c.optString("link"), "at", now - i, "read", now, "state", "new", "spam", SPAM.matcher(text).find(), "tips", tips);
      known.put(id, n);
      list.add(n);
      fresh++;
    }
    if (ok) hearts(office, to, list, now);
    list.sort((a, b) -> Long.compare(b.optLong("at"), a.optLong("at")));
    list.removeIf(c -> now - c.optLong("read", c.optLong("at")) > 30 * Plan.DAY);
    put(data, "all", new JSONArray(list.subList(0, Math.min(1500, list.size()))));
    save();
    if (fresh > 0) pilot.changed();
  }

  // -------------------------------------------------------------- the hearts

  private boolean loves() {
    return !store.setting("hearts").equals("0");
  }

  static boolean good(JSONObject c) {
    return !c.optBoolean("spam") && !BAD.matcher(c.optString("text")).find();
  }

  /** Good comments get a heart, a few at a time and never more than a person would give in a day. */
  private void hearts(String office, String to, List<JSONObject> list, long now) {
    JSONObject rest = map(data, "restHearts");
    String k = office + "|" + to;
    if (!loves() || rest.optLong(k) > now || pilot.errands.has(office, to, "heart")) return;
    int did = 0;
    JSONArray part = new JSONArray();
    for (JSONObject c : list) {
      if (!c.optString("office").equals(office) || !c.optString("to").equals(to)) continue;
      if (now - c.optLong("heartAt") < Plan.DAY) did++;
      else if (c.optInt("heart") == 0 && c.optInt("noHeart") < 2 && c.optLong("read") == now && !c.optString("state").equals("gone") && good(c) && part.length() < AT_ONCE) {
        JSONObject x = new JSONObject();
        put(x, "id", c.optString("id"), "who", c.optString("who"), "text", c.optString("text"));
        part.put(x);
      }
    }
    if (part.length() == 0 || did >= HEARTS) return;
    JSONObject data = new JSONObject();
    put(data, "list", part);
    int[] missed = {0};
    Errands.Errand e = pilot.errands.add(office, to, "heart", data, false, r -> {
      // Where no heart could be given at all, nobody presses around on that page until tomorrow.
      if (missed[0] >= part.length() || !r.optString("state").equals("ok")) {
        put(map(this.data, "restHearts"), k, System.currentTimeMillis() + Plan.DAY);
        save();
      }
    }, PAGE.get(to));
    if (e == null) return;
    e.most = 6 * 60_000L;
    e.one = r -> {
      JSONObject c = by(r.optString("id"));
      if (c == null) return;
      if (r.optBoolean("heart")) put(c, "heart", 1, "heartAt", System.currentTimeMillis());
      else {
        missed[0]++;
        put(c, "noHeart", c.optInt("noHeart") + 1);
      }
      save();
    };
  }

  // -------------------------------------------------------------- the answer

  /**
   * Sends what the member chose or wrote, one after the other in one visit for each account.
   * Those that cannot go are named with the reason; the others go.
   */
  JSONArray send(JSONArray all) {
    JSONArray wrong = new JSONArray();
    Map<String, JSONArray> by = new java.util.LinkedHashMap<>();
    long now = System.currentTimeMillis();
    for (int i = 0; i < all.length(); i++) {
      JSONObject a = all.optJSONObject(i);
      JSONObject c = a == null ? null : by(a.optString("id"));
      String said = a == null ? "" : a.optString("text").trim();
      String why = "";
      if (c == null) continue;
      JSONObject o = pilot.office(c.optString("office"));
      if (said.isEmpty()) why = "Write an answer first.";
      else if (c.optString("state").matches("queued|sending")) why = "It is on its way already.";
      else if (o == null || !reads(o, c.optString("to"))) why = "This account has to sign in first.";
      else {
        int same = 0;
        for (JSONObject x : all()) if (x != c && x.optString("office").equals(c.optString("office")) && (now - x.optLong("sent") < Plan.DAY || x.optString("state").equals("queued")) && Posts.plain(x.optString("reply")).equals(Posts.plain(said)) && !Posts.plain(said).isEmpty()) same++;
        if (same >= 3) why = "The same words went out " + same + " times today. Sites take that for spam, so choose another answer.";
      }
      if (!why.isEmpty()) {
        JSONObject w = new JSONObject();
        put(w, "id", c.optString("id"), "who", c.optString("who"), "why", why);
        wrong.put(w);
        continue;
      }
      put(c, "state", "queued", "reply", said, "why", "");
      JSONObject x = new JSONObject();
      put(x, "id", c.optString("id"), "who", c.optString("who"), "text", c.optString("text"), "reply", said, "heart", loves() && c.optInt("heart") == 0 && !c.optBoolean("spam"));
      by.computeIfAbsent(c.optString("office") + "|" + c.optString("to"), k -> new JSONArray()).put(x);
    }
    save();
    for (Map.Entry<String, JSONArray> e : by.entrySet()) {
      String[] k = e.getKey().split("\\|");
      JSONArray list = e.getValue();
      // Twelve in one go at most, so that a visit never takes too long.
      for (int from = 0; from < list.length(); from += 12) {
        JSONArray part = new JSONArray();
        List<String> open = new ArrayList<>();
        for (int i = from; i < Math.min(list.length(), from + 12); i++) {
          part.put(list.optJSONObject(i));
          open.add(list.optJSONObject(i).optString("id"));
        }
        JSONObject data = new JSONObject();
        put(data, "list", part);
        Errands.Errand x = pilot.errands.add(k[0], k[1], "reply", data, true, r -> {
          // Whatever has no answer yet: the one it was at is unsure, the others were not touched.
          boolean first = r.optString("state").equals("look");
          for (String id : new ArrayList<>(open)) {
            JSONObject one = new JSONObject();
            put(one, "sent", false, "sure", !first, "why", r.optString("text").isEmpty() ? "It was not sent" : r.optString("text"));
            first = false;
            sent(id, one);
          }
        }, PAGE.get(k[1]));
        if (x == null) continue;
        x.most = (3 + 2L * part.length()) * 60_000L;
        x.one = r -> {
          open.remove(r.optString("id"));
          sent(r.optString("id"), r);
        };
      }
    }
    pilot.tick();
    return wrong;
  }

  private void sent(String id, JSONObject r) {
    JSONObject c = by(id);
    if (c == null) return;
    long now = System.currentTimeMillis();
    if (r.optBoolean("heart")) put(c, "heart", 1, "heartAt", now);
    if (r.optBoolean("sent")) put(c, "state", "done", "sent", now, "why", "");
    else if (!r.optBoolean("sure")) put(c, "state", "look", "sent", now, "why", r.optString("why"));
    else put(c, "state", "failed", "why", r.optString("why"));
    save();
  }

  /** done, new or gone, as the member says. */
  void mark(String id, String state) {
    JSONObject c = by(id);
    if (c == null || !state.matches("done|new|gone")) return;
    put(c, "state", state, "why", "");
    save();
  }

  /** Two or three answers to choose from; nothing is sent by this. */
  void ideas(String id, boolean anew, Consumer<JSONObject> then) {
    JSONObject c = by(id);
    if (c == null) return;
    if (!anew && c.optJSONObject("ideas") != null) {
      then.accept(c.optJSONObject("ideas"));
      return;
    }
    JSONObject o = pilot.office(c.optString("office"));
    JSONObject p = pilot.posts.like(c.optString("office"), c.optString("to"), c.optString("video"));
    String about = p == null ? c.optString("video") : p.optString("title") + "\n" + p.optString("about");
    JSONObject was = c.optJSONObject("ideas");
    pilot.engine.think(
        keys -> Net.answers(keys, o == null ? "" : o.optString("name"), about, c.optString("who"), c.optString("text"), was == null ? "" : was.optString("all")),
        r -> {
          JSONObject got = r == null ? new JSONObject() : r;
          if (r == null) put(got, "error", "net");
          if (!got.has("error")) {
            put(c, "ideas", got);
            save();
          }
          then.accept(got);
        });
  }

  // ------------------------------------------------------------- the screens

  int open() {
    int n = 0;
    for (JSONObject c : all()) if (c.optString("state").equals("new") && !c.optBoolean("spam")) n++;
    return n;
  }

  JSONObject view() throws JSONException {
    long last = 0;
    JSONObject at = map(data, "at");
    for (java.util.Iterator<String> i = at.keys(); i.hasNext(); ) last = Math.max(last, at.optLong(i.next()));
    int reading = pilot.errands.waiting(), hearts = 0;
    for (JSONObject c : all()) if (Plan.day(c.optLong("heartAt")) == Plan.day(System.currentTimeMillis())) hearts++;
    return new JSONObject().put("open", open()).put("hearts", hearts).put("at", last).put("reading", reading).put("office", pilot.errands.now == null ? "" : pilot.errands.now.office).put("kind", pilot.errands.now == null ? "" : pilot.errands.now.kind);
  }

  String list() {
    JSONArray out = new JSONArray();
    for (JSONObject c : all()) if (out.length() < 400 && pilot.office(c.optString("office")) != null && !c.optString("state").equals("gone")) out.put(c);
    JSONObject r = new JSONObject();
    put(r, "all", out, "said", map(data, "said"), "at", map(data, "at"));
    return r.toString();
  }

  /** For the locked backup, and back from it. */
  String copy() {
    return data.toString();
  }

  void take(String text) {
    try {
      data = new JSONObject(text);
      for (JSONObject c : all()) if (c.optString("state").matches("sending|queued")) put(c, "state", "look", "why", "The phone was changed while it was sent");
      save();
    } catch (JSONException e) {
      android.util.Log.w("MultiFaceSave", "talk", e);
    }
  }

  void forget(String office) {
    List<JSONObject> list = all();
    list.removeIf(c -> c.optString("office").equals(office));
    put(data, "all", new JSONArray(list));
    save();
  }
}
