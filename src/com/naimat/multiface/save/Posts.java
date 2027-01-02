package com.naimat.multiface.save;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What went out, and where it stands. The word of a site right after Publish is not believed:
 * a post counts only when the account's own list shows it as public. Until then it is "checking",
 * and when it lies there as a draft or not at all, a member is told.
 */
final class Posts {
  private static final long MINUTE = 60_000L;
  /** When it is looked for, counted from the post. */
  private static final long[] LOOKS = {2 * MINUTE, 10 * MINUTE, 30 * MINUTE, 3 * 60 * MINUTE, 12 * 60 * MINUTE};
  /** What stands in the way, in words for a member. */
  static final Map<String, String> WORD =
      Map.of("refused", "was not taken by the site", "draft", "is still a draft", "private", "is private", "unlisted", "is unlisted", "scheduled", "is only scheduled", "blocked", "is blocked by the site", "missing", "is not in the list of the account", "unseen", "could not be checked");
  private final Pilot pilot;
  private final Store store;

  Posts(Pilot pilot, Store store) {
    this.pilot = pilot;
    this.store = store;
  }

  List<JSONObject> all() {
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

  static String same(JSONObject p) {
    return p.optString("post") + "|" + p.optString("office") + "|" + p.optString("to");
  }

  /** This account has taken a post from the app before, and it was found there. */
  boolean proved(String office, String to) {
    for (JSONObject p : all()) if (sure(p) && !p.optBoolean("word") && p.optString("office").equals(office) && p.optString("to").equals(to)) return true;
    return false;
  }

  /**
   * The first post of an account is still looked for, or was not found: no second one goes there before.
   * One from an older version that is only looked up now holds nobody back, and no other one for longer than a day.
   */
  boolean open(String office, String to) {
    boolean any = false;
    for (JSONObject p : all()) {
      if (!p.optString("office").equals(office) || !p.optString("to").equals(to)) continue;
      if (sure(p)) return false;
      any |= !p.optBoolean("again") && !p.optString("stand").matches("|again|refused") && System.currentTimeMillis() - p.optLong("at") < Plan.DAY;
    }
    return any;
  }

  /**
   * A post went out, or may have gone out, or did not go. The last one is no failure: it keeps
   * its place and waits for the next try. Only what a site refuses for good needs a member.
   */
  void add(JSONObject s, JSONObject e, String state, String text) {
    long now = System.currentTimeMillis();
    boolean failed = !state.matches("shared|look"), refused = failed && text.startsWith("Not published") && !text.toLowerCase(java.util.Locale.ROOT).contains("limit");
    long[] first = {now, 0};
    store.edit(d -> {
      JSONArray list = Store.list(d, "posts");
      // An earlier try that did not go gives way to this one; while it waits, the day of the first try stays.
      for (int i = list.length() - 1; i >= 0; i--) {
        JSONObject x = list.optJSONObject(i);
        if (x == null || !x.optString("stand").matches("again|refused") || !same(x).equals(same(s))) continue;
        if (failed) first[0] = Math.min(first[0], x.optLong("at"));
        first[1] = Math.max(first[1], x.optInt("times"));
        list.remove(i);
      }
      JSONObject was = by(s.optInt("no"));
      JSONObject p = was == null ? new JSONObject() : was;
      if (first[1] > 0) p.put("times", first[1]);
      p.put("no", s.optInt("no")).put("at", first[0]).put("office", s.optString("office")).put("to", s.optString("to")).put("post", s.optString("post")).put("title", s.optString("title"))
          .put("look", state.equals("look")).put("own", text.startsWith("You ")).put("next", failed ? 0 : now + after(0)).put("pictures", e != null && Pilot.pictures(e)).put("stand", refused ? "refused" : failed ? "again" : "checking").put("why", failed ? text : "");
      if (e != null) p.put("about", (e.optString("about") + "\n" + e.optString("description")).trim());
      if (was == null) list.put(p);
      while (list.length() > 3000) list.remove(0);
    });
    pilot.sheet.soon();
  }

  private JSONObject open(JSONObject d, int no) throws JSONException {
    JSONObject p = by(no);
    // Known before the post itself is through.
    if (p == null) Store.list(d, "posts").put(p = new JSONObject().put("no", no).put("at", System.currentTimeMillis()).put("next", 0));
    return p;
  }

  /** The site itself said its address while it was posted. */
  void link(int no, String link) {
    if (!link.matches("https://[\\w./?=&%:@+-]{8,300}")) return;
    String tidy = link.replaceFirst("https://youtu\\.be/([\\w-]{11}).*", "https://www.youtube.com/watch?v=$1");
    store.edit(d -> open(d, no).put("link", tidy));
  }

  /** Somebody claims a piece of the sound or the picture; the video goes out all the same. */
  void claimed(int no, String text) {
    store.edit(d -> open(d, no).put("claim", text));
  }

  JSONObject of(int no) {
    return by(no);
  }

  static boolean sure(JSONObject p) {
    return p.optString("stand").equals("confirmed");
  }

  /** The confirmed posts of an office since then, newest first. */
  List<JSONObject> since(String office, long from) {
    List<JSONObject> out = new ArrayList<>();
    for (JSONObject p : all()) if (p.optLong("at") >= from && p.optString("office").equals(office) && sure(p)) out.add(0, p);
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
    for (JSONObject p : all()) {
      if (p.optLong("next") <= 0 || p.optLong("next") > now || now - p.optLong("at") > 3 * Plan.DAY || p.optString("office").isEmpty()) continue;
      JSONObject o = pilot.office(p.optString("office"));
      String to = p.optString("to");
      if (o == null || !Rounds.in(o, to) || Rounds.gone(o, to) || pilot.kind(p.optString("office") + "|" + to).matches("login|check")) continue;
      if (pilot.errands.has(p.optString("office"), to, "posts")) continue;
      look(p, false);
      return;
    }
  }

  /** A member wants to know it now. */
  void again(int no) {
    JSONObject p = by(no);
    if (p == null || pilot.errands.has(p.optString("office"), p.optString("to"), "posts")) return;
    store.edit(d -> p.put("hand", true).remove("word"));
    look(p, true);
    pilot.tick();
  }

  private void look(JSONObject p, boolean hurry) {
    String to = p.optString("to");
    store.edit(d -> p.put("next", 0));
    try {
      java.util.regex.Matcher id = java.util.regex.Pattern.compile("(?:v=|/video/|/reel/|/posts/)([\\w-]{8,})").matcher(p.optString("link"));
      pilot.errands.add(p.optString("office"), to, "posts", new JSONObject().put("words", p.optString("title")).put("id", id.find() ? id.group(1) : ""), hurry, r -> heard(p, r),
          to.equals("yt") ? new String[] {"/videos/short", "/videos/upload"} : to.equals("tt") ? new String[] {"/tiktokstudio/content"}
              : p.optBoolean("pictures") ? new String[] {"/me/", "/professional_dashboard/content/content_library/"} : new String[] {"/professional_dashboard/content/content_library/", "/me/"});
    } catch (JSONException e) {
      // Plain words always go in.
    }
  }

  private void heard(JSONObject p, JSONObject r) {
    // Somebody has answered while this look was on its way: a person's word stands.
    if (p.optBoolean("word") || by(p.optInt("no")) != p) return;
    long now = System.currentTimeMillis();
    boolean ok = r.optString("state").equals("ok"), read = ok && r.optInt("n") > 0, hand = p.optBoolean("hand");
    String link = r.optString("link"), stand = r.optString("stand"), to = p.optString("to");
    int looks = p.optInt("looks") + (ok ? 1 : 0), tries = p.optInt("tries") + 1;
    boolean there = !link.isEmpty(), bad = WORD.containsKey(stand);
    // Facebook's own list says nothing beside a post that everybody can see.
    boolean live = there && (stand.equals("live") || stand.isEmpty() && to.equals("fb"));
    boolean late = looks >= 4 || hand;
    String is = live ? "confirmed" : bad ? (looks >= 2 || hand ? stand : "checking") : stand.equals("review") ? "checking" : !ok ? (tries >= 8 ? "unseen" : "") : !late ? "checking" : read && !there ? "missing" : "unseen";
    if (p.optBoolean("again")) {
      // Held back by the version before because of a claim: it goes out now, unless somebody published it meanwhile.
      if (!ok && tries < 4) {
        store.edit(d -> p.put("tries", tries).put("next", now + after(0)));
        return;
      }
      store.edit(d -> {
        p.remove("again");
        Store.map(d, "pace").remove(Register.key(p.optString("post"), p.optString("office"), to));
      });
      if (!live && !there) {
        if (read) anew(p, "It was not on the account, so it goes now");
        else {
          // The list could not be read, so only a person knows.
          store.edit(d -> p.put("looks", 9).put("tries", 9));
          stand(p, "unseen");
        }
        return;
      }
    }
    // The account's list was read four times over three hours and the post is not there: it goes once more
    // by itself. Only where the list has proved right before, and never after a person had it in hand.
    if (is.equals("missing") && !hand && !p.optBoolean("own") && p.optInt("times") < 1 && proved(p.optString("office"), to)) {
      store.edit(d -> p.put("times", 1));
      anew(p, "It did not show up on the account, so it goes once more");
      return;
    }
    store.edit(d -> {
      p.put("looks", looks).put("tries", tries);
      p.remove("hand");
      if (link.startsWith("https://")) p.put("link", link);
      if (r.optBoolean("claim") && p.optString("claim").isEmpty()) p.put("claim", "Claimed content");
      if (r.optBoolean("away") && !p.optBoolean("away")) {
        p.put("away", true);
        JSONObject o = pilot.office(p.optString("office"));
        pilot.note((o == null ? "" : o.optString("name") + ": ") + "a video cannot be seen in its own country", "\"" + p.optString("title") + "\" is out, but a claim blocks it there. The rest of the world sees it.");
      }
      p.put("why", stand.equals("review") ? "The site still looks at it" : !ok ? r.optString("text") : "");
      if (!is.equals("confirmed") && tries < 12 && looks < LOOKS.length + 1) p.put("next", ok ? Math.max(now + (Net.check ? 6000 : MINUTE), p.optLong("at") + after(looks)) : now + (Net.check ? 9000 : 20 * MINUTE));
    });
    if (!is.isEmpty()) stand(p, is);
    store.flush();
  }

  /** Back into the line, on its old place. */
  private void anew(JSONObject p, String why) {
    store.edit(d -> p.put("stand", "again").put("why", why).put("next", 0));
    pilot.look(p.optInt("no"), p, false);
    pilot.sheet.soon();
    store.flush();
  }

  private void stand(JSONObject p, String is) {
    String was = p.optString("stand");
    int no = p.optInt("no");
    JSONObject o = pilot.office(p.optString("office"));
    if (was.equals(is) || o == null) return;
    long now = System.currentTimeMillis();
    store.edit(d -> {
      p.put("stand", is);
      if (is.equals("confirmed")) p.put("seen", now).put("look", false);
    });
    String site = Sites.NAME.get(p.optString("to")), title = p.optString("title").replaceAll("\\s+", " ");
    if (is.equals("confirmed")) {
      Call.untell(pilot.app, "gone" + no);
      pilot.look(no, p, true);
      String more = p.optString("claim").isEmpty() ? "" : " Somebody claims a part of it.";
      if (!store.setting("tell").equals("0")) Call.done(pilot.app, "done" + no, "Confirmed: " + o.optString("name") + ", " + site, title + "." + more, p.optString("link"));
      pilot.gram.done(o.optString("name"), site, title, p.optString("link"), more.trim());
    } else if (!is.equals("checking")) {
      Call.tell(pilot.app, "gone" + no, o.optString("name") + ", " + site + ": a post " + WORD.getOrDefault(is, "is not public"), "\"" + title + "\" went out, but it " + WORD.getOrDefault(is, "is not public") + ". Open MultiFace, Needs you.");
    }
    pilot.sheet.soon();
    pilot.changed();
  }

  /** The member looked at it: it is there, or it goes once more. */
  void answer(int no, boolean there) {
    JSONObject p = by(no);
    if (p == null) return;
    store.edit(d -> p.put("next", 0).put("word", true));
    if (there) stand(p, "confirmed");
    else {
      store.edit(d -> p.put("stand", "again").put("why", "You want it posted again").put("next", 0));
      pilot.retry(p.optString("post"), p.optString("office"), p.optString("to"));
      pilot.look(no, p, false);
    }
    Call.untell(pilot.app, "gone" + no);
    pilot.sheet.soon();
  }

  /** Only a member leaves a video out; it is noted, so that it does not come back. */
  void skip(int no) {
    JSONObject p = by(no);
    if (p == null) return;
    store.register.put(Register.key(p.optString("post"), p.optString("office"), p.optString("to")), Register.SKIP);
    pilot.retry(p.optString("post"), p.optString("office"), p.optString("to"));
    store.edit(d -> {
      JSONArray list = Store.list(d, "posts");
      for (int i = list.length() - 1; i >= 0; i--) if (list.optJSONObject(i) == p) list.remove(i);
    });
    Call.untell(pilot.app, "gone" + no);
  }

  /** The time of the last confirmed post of an office, 0 when there is none. */
  long last(String office) {
    long at = 0;
    for (JSONObject p : all()) if (sure(p) && p.optString("office").equals(office)) at = Math.max(at, p.optLong("at"));
    return at;
  }

  /** The last post on one site: when it went out, and whether the account shows it. */
  long[] last(String office, String to) {
    long at = 0, sure = 0;
    for (JSONObject p : all()) {
      if (!p.optString("office").equals(office) || !p.optString("to").equals(to) || p.optLong("at") <= at) continue;
      if (!sure(p) && !p.optString("stand").equals("checking")) continue;
      at = p.optLong("at");
      sure = sure(p) ? 1 : 0;
    }
    return new long[] {at, sure};
  }

  /** What counts: [time, office, site], the oldest first. */
  List<Object[]> counts(JSONArray log, long from) {
    List<Object[]> out = new ArrayList<>();
    for (int i = 0; i < log.length(); i++) {
      JSONArray l = log.optJSONArray(i);
      JSONObject o = pilot.office(l.optString(1));
      // The old apps of an office can only give their own word.
      if (l.optLong(0) >= from && l.optString(3).equals("shared") && (o == null || !Rounds.in(o, l.optString(2)))) out.add(new Object[] {l.optLong(0), l.optString(1), l.optString(2)});
    }
    for (JSONObject p : all()) if (p.optLong("at") >= from && sure(p)) out.add(new Object[] {p.optLong("at"), p.optString("office"), p.optString("to")});
    return out;
  }

  /** Those that are not as they should be for "Needs you", and where each one stands. */
  void view(JSONObject v) throws JSONException {
    JSONArray lost = new JSONArray();
    JSONArray wait = new JSONArray();
    JSONObject links = new JSONObject();
    long week = System.currentTimeMillis() - 8 * Plan.DAY;
    for (JSONObject p : all()) {
      String s = p.optString("stand");
      if (p.optLong("at") < week || s.isEmpty()) continue;
      if (WORD.containsKey(s)) lost.put(new JSONObject().put("no", p.optInt("no")).put("office", p.optString("office")).put("to", p.optString("to")).put("title", p.optString("title")).put("at", p.optLong("at")).put("stand", s).put("word", WORD.get(s)).put("why", p.optString("why")).put("asked", p.optBoolean("hand")));
      if (s.equals("checking")) wait.put(new JSONObject().put("no", p.optInt("no")).put("office", p.optString("office")).put("to", p.optString("to")).put("title", p.optString("title")).put("next", p.optLong("next")).put("why", p.optString("why")));
      links.put("" + p.optInt("no"), new JSONArray().put(p.optString("link")).put(s).put(p.optLong("seen")).put(p.optString("claim")).put(p.optBoolean("away")).put(p.optString("why")).put(p.optString("post")));
    }
    v.put("lost", lost).put("links", links).put("checking", wait);
  }
}
