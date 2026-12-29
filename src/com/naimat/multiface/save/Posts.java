package com.naimat.multiface.save;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What went out, with its public address. Some time after a post the app looks into
 * the account's own list whether it really stands there, and tells at once if not.
 */
final class Posts {
  private static final long MINUTE = 60_000L;
  /** When it is looked for, counted from the post. */
  private static final long[] LOOKS = {20 * MINUTE, 3 * 60 * MINUTE, 12 * 60 * MINUTE};
  private final Pilot pilot;
  private final Store store;

  Posts(Pilot pilot, Store store) {
    this.pilot = pilot;
    this.store = store;
  }

  private List<JSONObject> all() {
    List<JSONObject> out = new ArrayList<>();
    JSONArray a = store.live().optJSONArray("posts");
    for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
    return out;
  }

  private JSONObject by(int no) {
    for (JSONObject p : all()) if (p.optInt("no") == no) return p;
    return null;
  }

  private static long after(int looks) {
    return Net.check ? 9000L * (looks + 1) : LOOKS[Math.min(looks, LOOKS.length - 1)];
  }

  /** A post went out, or may have gone out. */
  void add(JSONObject s, JSONObject e, String state) {
    long now = System.currentTimeMillis();
    store.edit(d -> {
      JSONArray list = Store.list(d, "posts");
      JSONObject was = by(s.optInt("no"));
      JSONObject p = was == null ? new JSONObject() : was;
      p.put("no", s.optInt("no")).put("at", now).put("office", s.optString("office")).put("to", s.optString("to")).put("post", s.optString("post")).put("title", s.optString("title"))
          .put("look", state.equals("look")).put("next", now + after(0)).put("pictures", e != null && Pilot.pictures(e));
      if (e != null) p.put("about", (e.optString("about") + "\n" + e.optString("description")).trim());
      if (was == null) list.put(p);
      while (list.length() > 3000) list.remove(0);
    });
  }

  /** The site itself said its address while it was posted. */
  void link(int no, String link) {
    if (!link.matches("https://[\\w./?=&%:@+-]{8,300}")) return;
    String tidy = link.replaceFirst("https://youtu\\.be/([\\w-]{11}).*", "https://www.youtube.com/watch?v=$1");
    store.edit(d -> {
      JSONObject p = by(no);
      if (p != null) p.put("link", tidy);
      else Store.list(d, "posts").put(new JSONObject().put("no", no).put("at", System.currentTimeMillis()).put("link", tidy).put("next", Long.MAX_VALUE));
    });
  }

  JSONObject of(int no) {
    return by(no);
  }

  /** The posts of an office since then, newest first. */
  List<JSONObject> since(String office, long from) {
    List<JSONObject> out = new ArrayList<>();
    for (JSONObject p : all()) if (p.optLong("at") >= from && p.optString("office").equals(office) && !p.optBoolean("missing") && !p.optBoolean("look")) out.add(0, p);
    return out;
  }

  /** What is known about a video, found by the words that a site shows for it. */
  JSONObject like(String office, String to, String title) {
    String want = plain(title);
    JSONObject best = null;
    for (JSONObject p : all()) {
      if (!p.optString("office").equals(office) || !p.optString("to").equals(to)) continue;
      String t = plain(p.optString("title"));
      if (want.length() > 3 && t.length() > 3 && (want.startsWith(t.substring(0, Math.min(30, t.length()))) || t.startsWith(want.substring(0, Math.min(30, want.length()))))) best = p;
    }
    return best;
  }

  static String plain(String s) {
    return s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
  }

  void step(long now) {
    if (store.setting("proof").equals("0")) return;
    for (JSONObject p : all()) {
      if (p.optLong("next") <= 0 || p.optLong("next") > now || now - p.optLong("at") > 3 * Plan.DAY) continue;
      JSONObject o = pilot.office(p.optString("office"));
      String to = p.optString("to");
      if (o == null || !Rounds.in(o, to) || Rounds.gone(o, to) || !pilot.kind(p.optString("office") + "|" + to).isEmpty()) continue;
      if (pilot.errands.has(p.optString("office"), to, "posts")) continue;
      look(p, false);
      return;
    }
  }

  void look(JSONObject p, boolean hurry) {
    String to = p.optString("to");
    store.edit(d -> p.put("next", 0));
    try {
      pilot.errands.add(p.optString("office"), to, "posts", new JSONObject().put("words", p.optString("title")), hurry, r -> heard(p, r),
          to.equals("yt") ? new String[] {"/videos/short", "/videos/upload"} : to.equals("tt") ? new String[] {"/tiktokstudio/content"}
              : p.optBoolean("pictures") ? new String[] {"/me/", "/professional_dashboard/content/content_library/"} : new String[] {"/professional_dashboard/content/content_library/", "/me/"});
    } catch (JSONException e) {
      // Plain words always go in.
    }
  }

  private void heard(JSONObject p, JSONObject r) {
    long now = System.currentTimeMillis();
    boolean read = r.optString("state").equals("ok") && r.optInt("n") > 0;
    String link = r.optString("link");
    int looks = p.optInt("looks") + (r.optString("state").equals("ok") ? 1 : 0);
    store.edit(d -> {
      p.put("looks", looks);
      if (!link.isEmpty()) {
        p.put("sure", true).put("seen", now);
        p.remove("missing");
        if (link.startsWith("https://")) p.put("link", link);
      } else if (read && looks >= LOOKS.length) p.put("missing", true);
      // A list that could not be read says nothing: it is looked at a few more times, then left.
      else if (looks < LOOKS.length + 2) p.put("next", r.optString("state").equals("ok") ? p.optLong("at") + after(looks) : now + (Net.check ? 9000 : 40 * MINUTE));
    });
    JSONObject o = pilot.office(p.optString("office"));
    if (o == null) return;
    if (!link.isEmpty() && p.optBoolean("look")) {
      store.edit(d -> p.put("look", false));
      pilot.look(p.optInt("no"), true);
      pilot.note("A post was found", o.optString("name") + " on " + Sites.NAME.get(p.optString("to")) + ": it is there.");
    }
    if (p.optBoolean("missing") && !p.optBoolean("look")) Call.tell(pilot.app, "gone" + p.optInt("no"), o.optString("name") + ": a post is not there", "\"" + p.optString("title") + "\" went out to " + Sites.NAME.get(p.optString("to")) + ", but its list does not show it.");
    store.flush();
  }

  /** The member looked at it: it is fine, or it goes once more. */
  void answer(int no, boolean there) {
    JSONObject p = by(no);
    if (p == null) return;
    store.edit(d -> {
      p.remove("missing");
      if (there) p.put("sure", true);
      else p.put("look", true).put("next", 0);
    });
    if (!there) pilot.look(no, false);
    Call.untell(pilot.app, "gone" + no);
  }

  /** The missing ones for "Needs you", and the addresses for the list of what went out. */
  void view(JSONObject v) throws JSONException {
    JSONArray missing = new JSONArray();
    JSONObject links = new JSONObject();
    long week = System.currentTimeMillis() - 8 * Plan.DAY;
    for (JSONObject p : all()) {
      if (p.optLong("at") < week) continue;
      if (p.optBoolean("missing")) missing.put(new JSONObject().put("no", p.optInt("no")).put("office", p.optString("office")).put("to", p.optString("to")).put("title", p.optString("title")).put("at", p.optLong("at")));
      if (!p.optString("link").isEmpty() || p.optBoolean("sure")) links.put("" + p.optInt("no"), new JSONArray().put(p.optString("link")).put(p.optBoolean("sure")));
    }
    v.put("lost", missing).put("links", links);
  }
}
