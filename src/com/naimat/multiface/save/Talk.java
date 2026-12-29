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
      for (String to : Sites.ALL) {
        String k = o.optString("id") + "|" + to;
        if (!reads(o, to) || pilot.errands.has(o.optString("id"), to, "talk")) continue;
        boolean due = now - at.optLong(k) > (Net.check ? 25_000L : 6 * HOUR) || soon.optLong(k) > 0 && soon.optLong(k) < now;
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
      JSONObject was = known.get(id);
      if (was != null) {
        put(was, "when", c.optString("when"), "read", now);
        continue;
      }
      JSONObject n = new JSONObject();
      put(n, "id", id, "office", office, "to", to, "who", who, "text", text, "when", c.optString("when"), "video", c.optString("video"), "link", c.optString("link"), "at", now - i, "read", now, "state", "new", "spam", SPAM.matcher(text).find());
      known.put(id, n);
      list.add(n);
      fresh++;
    }
    list.sort((a, b) -> Long.compare(b.optLong("at"), a.optLong("at")));
    list.removeIf(c -> now - c.optLong("read", c.optLong("at")) > 30 * Plan.DAY);
    put(data, "all", new JSONArray(list.subList(0, Math.min(1500, list.size()))));
    save();
    if (fresh > 0) pilot.changed();
  }

  // -------------------------------------------------------------- the answer

  /** Sends what the member wrote; "" or why not. */
  String reply(String id, String text) {
    JSONObject c = by(id);
    String said = text.trim();
    if (c == null || said.isEmpty()) return "Write an answer first.";
    if (c.optString("state").matches("queued|sending")) return "It is on its way already.";
    JSONObject o = pilot.office(c.optString("office"));
    if (o == null || !reads(o, c.optString("to"))) return "This account has to sign in first.";
    int same = 0;
    long now = System.currentTimeMillis();
    for (JSONObject x : all()) if (x != c && x.optString("office").equals(c.optString("office")) && now - x.optLong("sent") < Plan.DAY && Posts.plain(x.optString("reply")).equals(Posts.plain(said)) && !Posts.plain(said).isEmpty()) same++;
    if (same >= 2) return "The same words went out " + same + " times today. Sites take that for spam, so write it a little differently.";
    put(c, "state", "queued", "reply", said, "why", "");
    save();
    try {
      pilot.errands.add(c.optString("office"), c.optString("to"), "reply", new JSONObject().put("who", c.optString("who")).put("text", c.optString("text")).put("reply", said), true, r -> sent(c.optString("id"), r), PAGE.get(c.optString("to")));
    } catch (JSONException e) {
      return "That did not work.";
    }
    pilot.tick();
    return "";
  }

  private void sent(String id, JSONObject r) {
    JSONObject c = by(id);
    if (c == null) return;
    long now = System.currentTimeMillis();
    if (r.optString("state").equals("ok") && r.optBoolean("sent")) put(c, "state", "done", "sent", now, "why", "");
    else if (r.optString("state").equals("look") || r.optString("state").equals("ok") && !r.optBoolean("sure")) put(c, "state", "look", "sent", now, "why", r.optString("why", r.optString("text")));
    else put(c, "state", "failed", "why", r.optString("why", r.optString("text", "The office is not there any more")));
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
    int reading = pilot.errands.waiting();
    return new JSONObject().put("open", open()).put("at", last).put("reading", reading).put("office", pilot.errands.now == null ? "" : pilot.errands.now.office).put("kind", pilot.errands.now == null ? "" : pilot.errands.now.kind);
  }

  String list() {
    JSONArray out = new JSONArray();
    for (JSONObject c : all()) if (out.length() < 400 && pilot.office(c.optString("office")) != null && !c.optString("state").equals("gone")) out.put(c);
    JSONObject r = new JSONObject();
    put(r, "all", out, "said", map(data, "said"), "at", map(data, "at"));
    return r.toString();
  }

  void forget(String office) {
    List<JSONObject> list = all();
    list.removeIf(c -> c.optString("office").equals(office));
    put(data, "all", new JSONArray(list));
    save();
  }
}
