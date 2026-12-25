package com.naimat.multiface.save;

import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Whose video goes where, and when. One post at a time over all accounts. An
 * account that posts by itself takes its newest video that was never sent, so
 * many times in 24 hours, with a gap in between, for as long as videos are
 * there. A video that was sent once is remembered and not sent again.
 *
 * States of a post: waiting, running, shared, look (the last press was made
 * but its result was not seen), failed, opened (a member finishes it in Studio).
 */
final class Sends {
  private static final long MINUTE = 60_000L;
  private static final long DAY = 24 * 60 * MINUTE;
  private static final String[] PLACES = {"fb", "yt"};
  private final Engine engine;
  private final Store store;

  Sends(Engine engine) {
    this.engine = engine;
    store = engine.store;
  }

  // -------------------------------------------------------------- accounts

  JSONObject office(String id) {
    JSONArray a = store.copy().optJSONArray("offices");
    for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i).optString("id").equals(id)) return a.optJSONObject(i);
    return null;
  }

  /** Keeps an account; the answer is "" or what is missing. One app belongs to one account only. */
  String save(JSONObject o) throws JSONException {
    if (o.optString("name").isEmpty()) return "Write a name.";
    if (o.optString("fb").isEmpty() && o.optString("yt").isEmpty()) return "Choose a Studio or a Facebook app.";
    if (!o.optString("fb").isEmpty() && o.optString("page").isEmpty()) return "Write the Page name, exactly as Facebook writes it.";
    if (!o.optString("yt").isEmpty() && o.optString("kids").isEmpty()) return "Choose if the videos are made for kids.";
    if (o.optBoolean("auto") && o.optString("source").isEmpty()) return "Choose whose videos are posted.";
    JSONArray all = store.copy().optJSONArray("offices");
    for (int i = 0; all != null && i < all.length(); i++) {
      JSONObject x = all.getJSONObject(i);
      if (x.optString("id").equals(o.optString("id"))) continue;
      for (String to : PLACES) {
        if (!o.optString(to).isEmpty() && x.optString(to).equals(o.optString(to))) return "This app already belongs to " + x.optString("name") + ".";
      }
    }
    if (o.optString("id").isEmpty()) o.put("id", "o" + Long.toString(System.currentTimeMillis(), 36));
    // Saving means it was looked at, so a stop is lifted.
    for (String to : PLACES) o.put(to + "Hold", "").put(to + "From", System.currentTimeMillis());
    store.edit(
        d -> {
          JSONArray list = Store.list(d, "offices");
          for (int i = 0; i < list.length(); i++) {
            if (list.getJSONObject(i).optString("id").equals(o.getString("id"))) {
              list.put(i, o);
              return;
            }
          }
          list.put(o);
        });
    tick();
    return "";
  }

  private void office(String id, Store.Edit edit) {
    store.edit(
        d -> {
          JSONArray list = Store.list(d, "offices");
          for (int i = 0; i < list.length(); i++) if (list.getJSONObject(i).optString("id").equals(id)) edit.on(list.getJSONObject(i));
        });
  }

  /** Lets a stopped place go on. */
  void release(String id, String to) {
    office(id, o -> o.put(to + "Hold", "").put(to + "From", System.currentTimeMillis()));
    tick();
  }

  void dropOffice(String id) {
    store.edit(
        d -> {
          JSONArray list = Store.list(d, "offices");
          for (int i = list.length() - 1; i >= 0; i--) if (list.getJSONObject(i).optString("id").equals(id)) list.remove(i);
          JSONArray s = Store.list(d, "sends");
          for (int i = s.length() - 1; i >= 0; i--) {
            JSONObject x = s.getJSONObject(i);
            if (x.optString("office").equals(id) && x.optString("state").equals("waiting")) s.remove(i);
          }
        });
  }

  // -------------------------------------------------------------- the line

  private static String mark(String entry, String office, String to) {
    return entry + "|" + office + "|" + to;
  }

  private static String wrong(JSONObject e) {
    JSONArray media = e.optJSONArray("media");
    if (media == null || media.length() != 1 || !e.optBoolean("video")) return "Only single videos are posted by themselves. Photos are off.";
    JSONArray t = e.optJSONArray("titles");
    if (t == null || t.optString(0).trim().isEmpty()) return "This video has no title yet.";
    return "";
  }

  /** A member chose this video: it is next, without a gap. */
  String add(String entry, String office, String to, boolean again) throws JSONException {
    JSONObject o = office(office);
    JSONObject e = store.entry(entry);
    if (o == null || e == null || o.optString(to).isEmpty()) return "Choose the app of this account first.";
    String w = wrong(e);
    if (!w.isEmpty()) return w;
    JSONObject d = store.copy();
    if (!again && Store.map(d, "sent").has(mark(entry, office, to))) return "again";
    JSONArray all = Store.list(d, "sends");
    for (int i = 0; i < all.length(); i++) {
      JSONObject s = all.getJSONObject(i);
      if (s.optString("state").matches("waiting|running") && mark(s.optString("entry"), s.optString("office"), s.optString("to")).equals(mark(entry, office, to))) {
        return "It is already on the board.";
      }
    }
    put(entry, office, to, "waiting", false);
    tick();
    return "";
  }

  private int put(String entry, String office, String to, String state, boolean auto) {
    int[] no = {0};
    store.edit(
        d -> {
          no[0] = d.optInt("sendNo") + 1;
          d.put("sendNo", no[0]);
          JSONArray list = Store.list(d, "sends");
          list.put(new JSONObject().put("no", no[0]).put("entry", entry).put("office", office).put("to", to).put("state", state).put("auto", auto).put("at", System.currentTimeMillis()));
          for (int i = 0; list.length() > 300 && i < list.length(); i++) {
            if (!list.getJSONObject(i).optString("state").matches("waiting|running")) list.remove(i--);
          }
        });
    return no[0];
  }

  /** A member finishes this one in Studio; it counts as sent. */
  void opened(String entry, String office) {
    int no = put(entry, office, "yt", "running", false);
    finished(no, "opened", "Opened in Studio");
  }

  private void change(int no, Store.Edit edit) {
    store.edit(
        d -> {
          JSONArray list = Store.list(d, "sends");
          for (int i = 0; i < list.length(); i++) if (list.getJSONObject(i).optInt("no") == no) edit.on(list.getJSONObject(i));
        });
    engine.changed();
  }

  /** Takes a post off the board, or stops the one that is running. */
  void drop(int no) {
    if (Poster.me != null && Poster.me.running(no)) {
      Poster.me.stop();
      return;
    }
    change(no, s -> s.put("state", s.optString("state").equals("waiting") ? "failed" : s.optString("state")).put("hidden", true));
  }

  void say(int no, String text) {
    change(no, s -> s.put("state", "running").put("text", text));
  }

  /** `held`: something is wrong with the account itself, so it is not tried again before a member looked. */
  void finished(int no, String state, String text) {
    boolean held = state.equals("held");
    String now = held ? "failed" : state;
    String[] of = {"", ""};
    store.edit(
        d -> {
          JSONArray list = Store.list(d, "sends");
          for (int i = 0; i < list.length(); i++) {
            JSONObject s = list.getJSONObject(i);
            if (s.optInt("no") != no) continue;
            s.put("state", now).put("text", text).put("end", System.currentTimeMillis());
            of[0] = s.optString("office");
            of[1] = s.optString("to");
            if (!now.equals("failed")) Store.map(d, "sent").put(mark(s.optString("entry"), of[0], of[1]), System.currentTimeMillis());
          }
        });
    if (now.equals("failed") && !text.startsWith("You stopped it") && !of[0].isEmpty()) {
      JSONObject o = office(of[0]);
      if (o != null && (held || fails(store.copy(), of[0], of[1], o.optLong(of[1] + "From")) >= 3)) {
        office(of[0], x -> x.put(of[1] + "Hold", text));
      }
    }
    engine.changed();
  }

  /** Failures one after the other, since the last post that went through. */
  private static int fails(JSONObject d, String office, String to, long from) {
    JSONArray all = d.optJSONArray("sends");
    int n = 0;
    for (int i = all == null ? -1 : all.length() - 1; i >= 0; i--) {
      JSONObject s = all.optJSONObject(i);
      if (!s.optString("office").equals(office) || !s.optString("to").equals(to) || s.optLong("end") < from) continue;
      if (s.optString("state").matches("shared|look")) break;
      if (s.optString("state").equals("failed") && !s.optString("text").startsWith("You stopped it")) n++;
    }
    return n;
  }

  private long gap() {
    try {
      return Math.max(5, Integer.parseInt(store.setting("gap"))) * MINUTE;
    } catch (NumberFormatException e) {
      return 150 * MINUTE;
    }
  }

  private int tellMinutes() {
    try {
      return Math.max(0, Integer.parseInt(store.setting("tell")));
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  /** Videos of this account that were never sent to this place, newest first. */
  private static JSONArray fresh(JSONObject d, JSONObject o, String to) throws JSONException {
    JSONArray out = new JSONArray();
    JSONArray entries = Store.list(d, "entries");
    JSONObject sent = Store.map(d, "sent");
    JSONArray sends = Store.list(d, "sends");
    for (int i = 0; i < entries.length(); i++) {
      JSONObject e = entries.getJSONObject(i);
      String id = e.optString("id");
      if (!e.optString("account").equals(o.optString("source")) || !wrong(e).isEmpty() || sent.has(mark(id, o.optString("id"), to))) continue;
      int bad = 0;
      for (int n = 0; n < sends.length(); n++) {
        JSONObject s = sends.getJSONObject(n);
        if (!mark(s.optString("entry"), s.optString("office"), s.optString("to")).equals(mark(id, o.optString("id"), to))) continue;
        // One that a member took off, or that failed twice, is left to the team.
        bad += s.optBoolean("hidden") || s.optString("text").startsWith("You stopped it") || s.optString("state").matches("waiting|running") ? 2 : s.optString("state").equals("failed") ? 1 : 0;
      }
      if (bad < 2) out.put(id);
    }
    return out;
  }

  /** When the account may post here next; 0 is now, -1 is not at all. */
  private long due(JSONObject d, JSONObject o, String to) throws JSONException {
    int per = o.optInt(to + "Day", 3);
    if (!o.optBoolean("auto") || o.optString(to).isEmpty() || per <= 0 || !o.optString(to + "Hold").isEmpty()) return -1;
    long now = System.currentTimeMillis();
    long at = 0;
    java.util.List<Long> day = new java.util.ArrayList<>();
    JSONArray sends = Store.list(d, "sends");
    for (int i = 0; i < sends.length(); i++) {
      JSONObject s = sends.getJSONObject(i);
      if (!s.optString("office").equals(o.optString("id")) || !s.optString("to").equals(to)) continue;
      long end = s.optLong("end");
      if (s.optString("state").matches("shared|look|opened")) {
        at = Math.max(at, end + gap());
        if (end > now - DAY) day.add(end);
      } else if (s.optString("state").equals("failed") && end > o.optLong(to + "From")) at = Math.max(at, end + 20 * MINUTE);
    }
    if (day.size() >= per) {
      java.util.Collections.sort(day);
      at = Math.max(at, day.get(day.size() - per) + DAY);
    }
    return at <= now ? 0 : at;
  }

  /** What the board shows of each account: videos left, and the time of the next post. */
  JSONObject plan(JSONObject d) throws JSONException {
    JSONObject out = new JSONObject();
    JSONArray all = Store.list(d, "offices");
    for (int i = 0; i < all.length(); i++) {
      JSONObject o = all.getJSONObject(i);
      JSONObject p = new JSONObject();
      for (String to : PLACES) if (!o.optString(to).isEmpty()) p.put(to, new JSONObject().put("left", fresh(d, o, to).length()).put("next", due(d, o, to)));
      out.put(o.optString("id"), p);
    }
    return out;
  }

  /** Starts the next post when nothing else runs. Called again and again. */
  void tick() {
    Poster p = Poster.me;
    if (p == null || p.busy() || !p.free()) return;
    try {
      JSONObject d = store.copy();
      JSONArray all = Store.list(d, "sends");
      for (int i = 0; i < all.length(); i++) {
        JSONObject s = all.getJSONObject(i);
        if (!s.optString("state").equals("waiting")) continue;
        start(p, s.optInt("no"), s.optString("entry"), s.optString("office"), s.optString("to"), 0);
        return;
      }
      String entry = "";
      String office = "";
      String place = "";
      long oldest = Long.MAX_VALUE;
      JSONArray offices = Store.list(d, "offices");
      for (int i = 0; i < offices.length(); i++) {
        JSONObject o = offices.getJSONObject(i);
        for (String to : PLACES) {
          if (due(d, o, to) != 0) continue;
          JSONArray f = fresh(d, o, to);
          if (f.length() == 0) continue;
          long last = 0;
          for (int n = 0; n < all.length(); n++) {
            JSONObject s = all.getJSONObject(n);
            if (s.optString("office").equals(o.optString("id")) && s.optString("to").equals(to)) last = Math.max(last, s.optLong("end"));
          }
          if (last >= oldest) continue;
          oldest = last;
          entry = f.getString(0);
          office = o.optString("id");
          place = to;
        }
      }
      if (!entry.isEmpty()) start(p, put(entry, office, place, "running", true), entry, office, place, tellMinutes());
    } catch (JSONException e) {
      android.util.Log.w("MultiFacePost", "tick", e);
    }
  }

  private void start(Poster p, int no, String entry, String office, String to, int minutes) throws JSONException {
    JSONObject o = office(office);
    JSONObject e = store.entry(entry);
    if (o == null || e == null || o.optString(to).isEmpty()) {
      finished(no, "failed", "The video or the account is not there any more");
      return;
    }
    String title = e.getJSONArray("titles").getString(0).trim();
    String more = (e.optString("description").trim() + "\n\n" + e.optJSONArray("hashtags").join(" ").replace("\"", "")).trim();
    String caption = to.equals("yt") ? more : (title + "\n\n" + more).trim();
    Uri video = Uri.parse(e.getJSONArray("media").getJSONObject(0).getString("uri"));
    say(no, "Starting");
    p.begin(new Send(no, to, o.optString(to), o.optString("page"), title, caption, o.optString("kids").equals("yes"), video), minutes);
  }
}
