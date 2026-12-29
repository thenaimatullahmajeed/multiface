package com.naimat.multiface.save;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A folder in Google Drive that a client shares with the office. It is opened in
 * the office's own room, with its own Google sign-in and its own internet. A
 * picture is one post, a folder inside is an album, a text file beside a picture
 * holds its words.
 */
final class Drive {
  static final String SITE = "drive";
  private static final Pattern FOLDER = Pattern.compile("(?:folders/|[?&]id=)([\\w-]{10,80})");
  private final Engine engine;
  /** What is being fetched right now, by its post. */
  private String now = "";

  Drive(Engine engine) {
    this.engine = engine;
  }

  static boolean is(String source) {
    return source.startsWith(SITE + ":");
  }

  /** `drive:folder` from a link to a folder, "" if it is none. */
  static String source(String text) {
    Matcher m = FOLDER.matcher(text == null ? "" : text);
    return m.find() ? SITE + ":" + m.group(1) : "";
  }

  private static String kind(String name) {
    String n = name.toLowerCase(java.util.Locale.ROOT);
    return n.matches(".*\\.(jpe?g|png|webp|heic|heif)") ? "p" : n.matches(".*\\.(mp4|mov|m4v)") ? "v" : "";
  }

  private JSONObject office(String source) {
    for (JSONObject o : engine.pilot.offices()) {
      JSONArray s = o.optJSONArray("sources");
      for (int i = 0; s != null && i < s.length(); i++) if (s.optString(i).equals(source) && engine.pilot.rounds.room(o) != null) return o;
    }
    return null;
  }

  // ------------------------------------------------------------- the folder

  void read(String source) {
    JSONObject o = office(source);
    if (o == null) {
      engine.feed.wrong(source, "room");
      return;
    }
    if (engine.pilot.errands.has(o.optString("id"), SITE, "list")) return;
    engine.feed.tried(source);
    JSONArray known = new JSONArray();
    JSONArray items = engine.feed.items(source);
    for (int i = 0; i < items.length(); i++) if (!items.optJSONObject(i).optString("text").isEmpty()) known.put(items.optJSONObject(i).optString("words"));
    try {
      engine.pilot.errands.add(o.optString("id"), SITE, "list", new JSONObject().put("known", known), false, r -> took(source, r), "https://drive.google.com/embeddedfolderview?id=" + source.substring(SITE.length() + 1) + "#list");
    } catch (JSONException e) {
      // Plain words always go in.
    }
  }

  private void took(String source, JSONObject r) {
    if (!r.optString("state").equals("ok")) {
      engine.feed.wrong(source, r.optString("state").matches("login|check") ? "login" : "slow");
      return;
    }
    JSONArray files = r.optJSONArray("files");
    List<JSONObject> out = new ArrayList<>();
    try {
      for (int i = 0; files != null && i < files.length(); i++) {
        JSONObject f = files.getJSONObject(i);
        JSONArray inner = f.optJSONArray("files");
        if (inner == null) {
          String k = kind(f.optString("name"));
          if (k.isEmpty()) continue;
          JSONObject x = new JSONObject().put("p", SITE + ":" + f.getString("id")).put("k", k).put("n", f.optString("name")).put("files", new JSONArray().put(f.getString("id")).put(f.optString("name")));
          // IMG_1.txt holds the words of IMG_1.jpg.
          String stem = f.optString("name").replaceFirst("\\.[^.]+$", "");
          for (int n = 0; n < files.length(); n++) {
            JSONObject t = files.getJSONObject(n);
            if (t.optString("name").equalsIgnoreCase(stem + ".txt")) x.put("words", t.getString("id")).put("text", t.optString("text"));
          }
          out.add(x);
          continue;
        }
        List<JSONObject> own = new ArrayList<>();
        JSONObject words = null;
        for (int n = 0; n < inner.length(); n++) {
          JSONObject t = inner.getJSONObject(n);
          if (kind(t.optString("name")).equals("p")) own.add(t);
          else if (t.optString("name").toLowerCase(java.util.Locale.ROOT).endsWith(".txt")) words = t;
        }
        if (own.isEmpty()) continue;
        own.sort((a, b) -> natural(a.optString("name")).compareTo(natural(b.optString("name"))));
        JSONArray all = new JSONArray();
        for (JSONObject t : own) all.put(t.getString("id")).put(t.optString("name"));
        JSONObject x = new JSONObject().put("p", SITE + ":" + f.getString("id")).put("k", "p").put("n", f.optString("name")).put("files", all);
        if (words != null) x.put("words", words.getString("id")).put("text", words.optString("text"));
        out.add(x);
      }
    } catch (JSONException e) {
      engine.feed.wrong(source, "slow");
      return;
    }
    engine.feed.folder(source, r.optString("name"), out);
  }

  /** 2.jpg comes before 10.jpg. */
  private static String natural(String name) {
    Matcher m = Pattern.compile("\\d+").matcher(name.toLowerCase(java.util.Locale.ROOT));
    // A StringBuffer: the other way is not there on Android 12.
    StringBuffer b = new StringBuffer();
    while (m.find()) m.appendReplacement(b, m.group().length() > 12 ? m.group() : String.format("%012d", Long.parseLong(m.group())));
    return m.appendTail(b).toString();
  }

  // -------------------------------------------------------------- the files

  boolean busy() {
    return !now.isEmpty();
  }

  boolean coming(String post) {
    return now.equals(post);
  }

  void bring(String source, JSONObject item) {
    JSONObject o = office(source);
    JSONArray files = item.optJSONArray("files");
    if (o == null || files == null || files.length() == 0 || busy()) return;
    now = item.optString("p");
    next(o.optString("id"), source, item, files, 0, new ArrayList<>());
  }

  private void next(String office, String source, JSONObject item, JSONArray files, int at, List<File> here) {
    if (at * 2 >= files.length() || at >= 40) {
      engine.come(source, item, here, ok -> now = "");
      return;
    }
    String id = files.optString(at * 2);
    File f = new File(engine.work(), "drive" + at);
    f.delete();
    try {
      engine.pilot.errands.add(office, SITE, "file", new JSONObject().put("file", f.getPath()), false,
          r -> {
            if (r.optString("state").equals("ok")) {
              here.add(f);
              next(office, source, item, files, at + 1, here);
              return;
            }
            for (File x : here) x.delete();
            now = "";
            boolean site = r.optString("state").matches("|proxy|net");
            engine.feed.failed(source, "", item.optString("p"), "failed", site ? "refused" : "file");
          },
          "https://drive.usercontent.google.com/download?id=" + id + "&export=download&confirm=t");
    } catch (JSONException e) {
      now = "";
    }
  }
}
