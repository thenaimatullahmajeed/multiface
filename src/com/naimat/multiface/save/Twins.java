package com.naimat.multiface.save;

import android.media.MediaMetadataRetriever;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * For creators whose accounts others use too: before a video goes out, YouTube is searched for it
 * in the creator's own browser. When the same words with the same length are there already, the
 * video is left out and the reason is kept. Off unless a member turns it on for a creator; while
 * it is off nothing here does any work.
 */
final class Twins {
  static final String URL = "https://www.youtube.com/results?search_query=";
  private static final long HOUR = 3600_000L;
  private final Pilot pilot;
  private boolean measuring;

  Twins(Pilot pilot) {
    this.pilot = pilot;
  }

  static boolean on(JSONObject o) {
    return o.optBoolean("twin");
  }

  private JSONObject all() {
    JSONObject x = pilot.store().live().optJSONObject("twins");
    return x == null ? new JSONObject() : x;
  }

  private static String key(JSONObject e, String office) {
    return e.optString("post") + "|" + office;
  }

  /** False while the look on YouTube for this video is still to come. */
  boolean free(JSONObject o, JSONObject e, long now) {
    if (!on(o) || Pilot.pictures(e) || begun(o, e)) return true;
    JSONObject x = all().optJSONObject(key(e, o.optString("id")));
    return x != null && (x.optBoolean("ok") || x.optString("link").isEmpty() && now - x.optLong("at") < 36 * HOUR);
  }

  /** One site has it from here already; what is on YouTube then may be our own. */
  private boolean begun(JSONObject o, JSONObject e) {
    for (String to : Pilot.PLACES) {
      Register.Mark m = pilot.store().register.get(Register.key(e.optString("post"), o.optString("id"), to));
      if (m != null && m.state().matches(Register.SHARED + "|" + Register.LOOK)) return true;
    }
    return false;
  }

  /** Looks for the next video of each creator that has this on, one at a time. */
  void step(long now) throws JSONException {
    if (measuring) return;
    for (JSONObject o : pilot.offices()) {
      if (!on(o) || !Rounds.works(o) || pilot.rounds.busy(o) || o.optLong("down") > 0 || o.optLong("twinNext") > now || pilot.errands.has(o.optString("id"), "yt", "twin")) continue;
      JSONObject next = null;
      // Only the very next one that could go; what waits for a site of its own holds nobody back.
      for (JSONObject e : pilot.rounds.line(o, now)) {
        if (Pilot.pictures(e) || pilot.rounds.open(o, e, now).isEmpty()) continue;
        if (!free(o, e, now)) next = e;
        break;
      }
      if (next == null) continue;
      look(o, next);
      return;
    }
  }

  private void look(JSONObject o, JSONObject e) {
    String id = o.optString("id"), entry = e.optString("id"), file = Pilot.files(e).length == 0 ? "" : Pilot.files(e)[0];
    if (e.optDouble("secs", 0) > 0) {
      ask(id, entry, e.optDouble("secs"));
      return;
    }
    measuring = true;
    new Thread(() -> {
      double secs = 0;
      MediaMetadataRetriever m = new MediaMetadataRetriever();
      try {
        m.setDataSource(pilot.app, android.net.Uri.parse(file));
        secs = Long.parseLong(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) / 1000.0;
      } catch (RuntimeException x) {
        android.util.Log.w("MultiFacePost", "length", x);
      } finally {
        try {
          m.release();
        } catch (java.io.IOException x) {
          // Nothing is left of it.
        }
      }
      double got = secs;
      new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
        measuring = false;
        JSONObject now = pilot.store().entry(entry);
        // A file that cannot be measured is met again where the post begins.
        if (now == null) return;
        if (got > 0) pilot.store().edit(d -> now.put("secs", got));
        if (got > 0) ask(id, entry, got);
        else keep(id, now, new JSONObject());
      });
    }, "length").start();
  }

  /** The first lines of the caption as somebody would type them into the search. */
  static List<String> lines(String caption, String title) {
    Set<String> out = new LinkedHashSet<>();
    StringBuilder two = new StringBuilder();
    int n = 0;
    for (String l : caption.split("\\R")) {
      String t = l.replaceAll("https?:\\S+", " ").replaceAll("[#@][\\p{L}\\p{M}\\p{N}_.]+", " ").replaceAll("[^\\p{L}\\p{M}\\p{N}'’&%,.!?:-]+", " ").replaceAll("\\s+", " ").trim();
      if (t.replaceAll("[^\\p{L}\\p{N}]", "").length() < 3) continue;
      two.append(two.length() == 0 ? "" : " ").append(t);
      out.add(Pilot.cut(two.toString(), 100));
      if (++n == 2) break;
    }
    if (!title.isBlank()) out.add(title.trim());
    return new ArrayList<>(out);
  }

  private void ask(String office, String entry, double secs) {
    JSONObject o = pilot.office(office), e = pilot.store().entry(entry);
    if (o == null || e == null) return;
    JSONArray titles = Pilot.list(e, "titles"), names = new JSONArray();
    List<String> lines = lines(e.optString("caption"), titles.optString(0));
    if (lines.isEmpty()) {
      keep(office, e, new JSONObject());
      return;
    }
    names.put(o.optString("name")).put(o.optString("page"));
    JSONArray sources = Pilot.list(o, "sources");
    for (int i = 0; i < sources.length(); i++) names.put(sources.optString(i).replaceFirst("^\\w+:", ""));
    String[] pages = new String[Math.min(2, lines.size())];
    for (int i = 0; i < pages.length; i++) pages[i] = URL + URLEncoder.encode(lines.get(i), StandardCharsets.UTF_8);
    try {
      pilot.errands.add(office, "yt", "twin", new JSONObject().put("lines", new JSONArray(lines)).put("names", names).put("secs", secs), false, r -> heard(office, entry, r), pages);
    } catch (JSONException x) {
      android.util.Log.w("MultiFacePost", "twin", x);
    }
  }

  private void heard(String office, String entry, JSONObject r) {
    JSONObject o = pilot.office(office), e = pilot.store().entry(entry);
    if (o == null || e == null) return;
    if (r.optString("state").equals("ok")) {
      keep(office, e, r);
      return;
    }
    // Not looked at: the video keeps its place and the search is tried again, later and later.
    long now = System.currentTimeMillis();
    int n = r.optString("state").matches("net|proxy|") ? o.optInt("twinBad") : o.optInt("twinBad") + 1;
    pilot.store().edit(d -> o.put("twinBad", n).put("twinWhy", r.optString("text")).put("twinNext", now + (Net.check ? 5_000 : Math.min(120, 10L << Math.min(n, 4)) * 60_000L)));
  }

  private void keep(String office, JSONObject e, JSONObject r) {
    JSONObject o = pilot.office(office);
    if (o == null) return;
    long now = System.currentTimeMillis();
    String link = r.optString("link"), post = e.optString("post");
    pilot.store().edit(d -> {
      JSONObject all = d.optJSONObject("twins");
      if (all == null) d.put("twins", all = new JSONObject());
      List<String> old = new ArrayList<>();
      for (java.util.Iterator<String> i = all.keys(); i.hasNext(); ) {
        String k = i.next();
        JSONObject x = all.getJSONObject(k);
        if (now - x.optLong("at") > (x.optString("link").isEmpty() ? 3 : 60) * Plan.DAY) old.add(k);
      }
      for (String k : old) all.remove(k);
      JSONObject x = new JSONObject().put("at", now).put("link", link);
      if (!link.isEmpty()) x.put("kind", r.optString("kind")).put("title", r.optString("title")).put("who", r.optString("who")).put("secs", r.optInt("secs")).put("mine", Pilot.list(e, "titles").optString(0)).put("entry", e.optString("id"));
      all.put(key(e, office), x);
      o.remove("twinBad");
      o.remove("twinWhy");
      o.remove("twinNext");
    });
    if (link.isEmpty()) return;
    for (String to : Pilot.PLACES) if (!o.optString(to).isEmpty() && !pilot.store().register.has(Register.key(post, office, to))) pilot.store().register.put(Register.key(post, office, to), Register.SKIP);
    pilot.gram.left(o.optString("name"), Pilot.list(e, "titles").optString(0), why(r), link);
    pilot.changed();
  }

  static String why(JSONObject x) {
    int s = x.optInt("secs");
    return (x.optString("kind").equals("matched") ? "Matched: the same title" : "Relevant: nearly the same title") + " and the same length, " + s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60 + (x.optString("who").isEmpty() ? "" : ", on " + x.optString("who"));
  }

  /** A member knows better: the video goes back into the line and is not looked for again. */
  void anyway(String post, String office) {
    JSONObject x = all().optJSONObject(post + "|" + office);
    if (x == null) return;
    for (String to : Pilot.PLACES) {
      Register.Mark m = pilot.store().register.get(Register.key(post, office, to));
      if (m != null && m.state().equals(Register.SKIP)) pilot.store().register.put(Register.key(post, office, to), Register.OPEN);
    }
    pilot.store().edit(d -> x.put("ok", true).put("link", "").put("at", System.currentTimeMillis()));
    pilot.changed();
  }

  /** Tries at once what did not work. */
  void again(String office) {
    JSONObject o = pilot.office(office);
    if (o != null) pilot.store().edit(d -> {
      o.remove("twinBad");
      o.remove("twinWhy");
      o.remove("twinNext");
    });
  }

  /** What was left out, the newest first. */
  JSONArray view() throws JSONException {
    List<JSONObject> out = new ArrayList<>();
    JSONObject all = all();
    for (java.util.Iterator<String> i = all.keys(); i.hasNext(); ) {
      String k = i.next();
      JSONObject x = all.getJSONObject(k);
      if (x.optString("link").isEmpty()) continue;
      int cut = k.lastIndexOf('|');
      out.add(new JSONObject().put("post", k.substring(0, cut)).put("office", k.substring(cut + 1)).put("id", x.optString("entry")).put("title", x.optString("mine")).put("link", x.optString("link")).put("why", why(x)).put("theirs", x.optString("title")).put("at", x.optLong("at")));
    }
    out.sort((a, b) -> Long.compare(b.optLong("at"), a.optLong("at")));
    return new JSONArray(out.subList(0, Math.min(40, out.size())));
  }
}
