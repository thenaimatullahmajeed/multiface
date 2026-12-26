package com.naimat.multiface.save;

import android.webkit.CookieManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** The two things the app fetches itself: the post's files, and Groq's answer. */
final class Net {
  /** Where the sites are. Only a test build is ever pointed elsewhere. */
  static String ig = "https://www.instagram.com";
  static String tt = "https://www.tiktok.com";
  static String groq = "https://api.groq.com/openai/v1";
  static boolean check = false;

  private Net() {}

  static String base(String site) {
    return site.equals(Links.TT) ? tt : ig;
  }

  static final class Refused extends IOException {
    final int status;

    Refused(int status) {
      super("http " + status);
      this.status = status;
    }
  }

  interface Progress {
    void at(long done, long total);
  }

  /** Downloads to `to`, going on where a broken connection stopped. */
  static void download(String site, String url, String agent, File to, Progress p) throws IOException {
    IOException last = null;
    for (int attempt = 0; attempt < 5; attempt++) {
      if (attempt > 0) sleep(1500L * attempt);
      try {
        part(site, url, agent, to, p);
        return;
      } catch (Refused e) {
        // A "no" is an answer, not a hiccup.
        if (e.status < 500) throw e;
        last = e;
      } catch (IOException e) {
        last = e;
      }
    }
    throw last;
  }

  private static void part(String site, String address, String agent, File to, Progress p)
      throws IOException {
    long have = to.length();
    URL url = new URL(address);
    HttpURLConnection c = null;
    for (int hop = 0; hop < 6; hop++) {
      boolean ok = url.getProtocol().equals("https") && Links.isFileServer(site, url.getHost());
      if (!ok && !check) throw new IOException("Unexpected file address");
      c = (HttpURLConnection) url.openConnection();
      c.setInstanceFollowRedirects(false);
      c.setConnectTimeout(20000);
      c.setReadTimeout(40000);
      c.setRequestProperty("User-Agent", agent);
      c.setRequestProperty("Referer", base(site) + "/");
      c.setRequestProperty("Accept-Encoding", "identity");
      String cookie = CookieManager.getInstance().getCookie(url.toString());
      if (cookie != null) c.setRequestProperty("Cookie", cookie);
      if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
      int s = c.getResponseCode();
      if (s / 100 != 3) break;
      String next = c.getHeaderField("Location");
      c.disconnect();
      if (next == null) throw new Refused(s);
      url = new URL(url, next);
    }
    try {
      int s = c.getResponseCode();
      if (s == 416 && have > 0) return;
      if (s != 200 && s != 206) throw new Refused(s);
      boolean goOn = s == 206;
      long done = goOn ? have : 0;
      long length = c.getContentLengthLong();
      long total = length < 0 ? -1 : done + length;
      try (InputStream in = c.getInputStream();
          FileOutputStream out = new FileOutputStream(to, goOn)) {
        byte[] b = new byte[64 * 1024];
        for (int n; (n = in.read(b)) > 0; ) {
          out.write(b, 0, n);
          done += n;
          p.at(done, total);
        }
      }
      if (total >= 0 && done < total) throw new IOException("Connection was cut");
      if (done == 0) throw new IOException("Empty file");
    } finally {
      c.disconnect();
    }
  }

  // ----------------------------------------------------------------- Groq

  /** Titles, a description and hashtags; `error` says why there are none. */
  static JSONObject captions(String[] keys, String caption, String language, String style)
      throws Exception {
    if (keys.length == 0) return new JSONObject().put("error", "nokey");
    String error = "net";
    int again = 1;
    for (int k = 0; k < keys.length; k++) {
      String key = keys[k];
      if (key.isEmpty()) continue;
      try {
        String model = model(key);
        JSONObject ask =
            new JSONObject()
                .put("model", model)
                .put("temperature", 0.7)
                .put("response_format", new JSONObject().put("type", "json_object"))
                .put(
                    "messages",
                    new JSONArray()
                        .put(
                            new JSONObject()
                                .put("role", "user")
                                .put("content", Captions.prompt(caption, language, style))));
        JSONObject r = new JSONObject(json(key, "/chat/completions", ask.toString()));
        JSONObject v =
            new JSONObject(
                r.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content"));
        // One more try when it kept a handle or a shop's words; after that they are cut out.
        if (Captions.dirty(v.optString("titles") + " " + v.optString("description")) && again-- > 0) {
          k--;
          continue;
        }
        JSONArray titles = new JSONArray();
        for (String t : strings(v.optJSONArray("titles"))) {
          String title = Captions.title(t, 100);
          if (!title.isEmpty() && titles.length() < 3) titles.put(title);
        }
        if (titles.length() == 0) {
          error = "groq";
          continue;
        }
        return new JSONObject()
            .put("titles", titles)
            .put("description", Captions.clean(v.optString("description")))
            .put("hashtags", new JSONArray(Captions.tags(strings(v.optJSONArray("hashtags")), 10)));
      } catch (Refused e) {
        error = e.status == 429 ? "limit" : e.status == 401 || e.status == 403 ? "badkey" : "groq";
      } catch (IOException e) {
        error = "net";
      } catch (org.json.JSONException e) {
        error = "groq";
      }
    }
    return new JSONObject().put("error", error);
  }

  /** A few emojis for a video without words, from a look at its scenes; two fires if nobody can tell. */
  static String emojis(String[] keys, byte[] scenes) {
    for (String key : scenes == null ? new String[0] : keys) {
      if (key.isEmpty()) continue;
      try {
        String eyes = model(key, "(?i).*(vision|-vl|scout|maverick|qwen3\\.\\d+-\\d+b|muse-spark).*");
        if (eyes.isEmpty()) continue;
        JSONArray parts =
            new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", "Three scenes of one short video, side by side. Answer with 2 or 3 emojis that fit what it shows. Only emojis, no words."))
                .put(new JSONObject().put("type", "image_url").put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + android.util.Base64.encodeToString(scenes, android.util.Base64.NO_WRAP))));
        JSONObject ask = new JSONObject().put("model", eyes).put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", parts)));
        String said = new JSONObject(json(key, "/chat/completions", ask.toString())).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content");
        // Some models think aloud first; only what follows is the answer.
        String e = Captions.emojis(said.substring(said.lastIndexOf("</think>") + 1), 3);
        if (!e.isEmpty()) return e;
      } catch (Exception x) {
        android.util.Log.w("MultiFaceSave", "emojis", x);
      }
    }
    return "\uD83D\uDD25\uD83D\uDD25";
  }

  static String model(String key) throws Exception {
    String m = model(key, ".*gpt-oss-120b.*", ".*llama.*70b.*", ".*");
    if (m.isEmpty()) throw new Refused(404);
    return m;
  }

  /** The first model of this key that is wanted, "" if there is none. */
  private static String model(String key, String... wanted) throws Exception {
    JSONArray all = new JSONObject(json(key, "/models", null)).getJSONArray("data");
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < all.length(); i++) {
      String id = all.getJSONObject(i).optString("id");
      if (!id.matches("(?i).*(whisper|tts|guard|orpheus).*")) ids.add(id);
    }
    for (String want : wanted) {
      for (String id : ids) if (id.matches(want)) return id;
    }
    return "";
  }

  private static List<String> strings(JSONArray a) {
    List<String> out = new ArrayList<>();
    for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
    return out;
  }

  private static String json(String key, String path, String body) throws IOException {
    HttpURLConnection c = (HttpURLConnection) new URL(groq + path).openConnection();
    c.setConnectTimeout(20000);
    c.setReadTimeout(60000);
    c.setRequestProperty("Authorization", "Bearer " + key);
    c.setRequestProperty("User-Agent", "MultiFace/2.0");
    try {
      if (body != null) {
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
      }
      if (c.getResponseCode() != 200) throw new Refused(c.getResponseCode());
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try (InputStream in = c.getInputStream()) {
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
      }
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    } finally {
      c.disconnect();
    }
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
