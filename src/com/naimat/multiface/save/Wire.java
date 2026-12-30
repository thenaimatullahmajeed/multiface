package com.naimat.multiface.save;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** What the Sheet and Telegram share: their addresses, sealed on this phone, and one quiet line to the outside. */
final class Wire {
  record Answer(int status, String text) {}

  static final ExecutorService line = Executors.newSingleThreadExecutor();
  private final SharedPreferences ties;
  private final java.util.Map<String, String> known = new java.util.concurrent.ConcurrentHashMap<>();

  Wire(Context app) {
    ties = app.getSharedPreferences("ties", 0);
  }

  /** "" when it is not set or cannot be read on this phone. */
  String get(String name) {
    String s = ties.getString(name, "");
    if (s.isEmpty()) return "";
    String was = known.get(name);
    if (was != null) return was;
    try {
      known.put(name, Store.open(s));
      return known.get(name);
    } catch (Exception e) {
      return "";
    }
  }

  boolean has(String name) {
    return !ties.getString(name, "").isEmpty();
  }

  void put(String name, String value) {
    known.remove(name);
    try {
      if (value.isEmpty()) ties.edit().remove(name).apply();
      else ties.edit().putString(name, Store.seal(value)).apply();
    } catch (Exception e) {
      android.util.Log.w("MultiFaceSave", "seal", e);
    }
  }

  /** The names of everything that is kept here; for the locked backup alone. */
  java.util.Set<String> names() {
    return new java.util.TreeSet<>(ties.getAll().keySet());
  }

  /** Sends JSON and reads the answer; Google answers from another address, to which it leads. `door` is the port of a proxy, or 0. */
  static Answer post(String address, String json, int door, int wait) throws IOException {
    return post(address, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8), door, wait);
  }

  /** One file with some words, as a page's own form would send it. */
  static Answer form(String address, org.json.JSONObject words, String field, String name, String type, byte[] file, int door) throws IOException {
    String cut = "mf" + Long.toString(System.nanoTime(), 36);
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    for (java.util.Iterator<String> i = words.keys(); i.hasNext(); ) {
      String k = i.next();
      b.write(("--" + cut + "\r\nContent-Disposition: form-data; name=\"" + k + "\"\r\n\r\n" + words.optString(k) + "\r\n").getBytes(StandardCharsets.UTF_8));
    }
    b.write(("--" + cut + "\r\nContent-Disposition: form-data; name=\"" + field + "\"; filename=\"" + name + "\"\r\nContent-Type: " + type + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
    b.write(file);
    b.write(("\r\n--" + cut + "--\r\n").getBytes(StandardCharsets.UTF_8));
    return post(address, "multipart/form-data; boundary=" + cut, b.toByteArray(), door, 15_000);
  }

  private static Answer post(String address, String type, byte[] body, int door, int wait) throws IOException {
    URL url = new URL(address);
    for (int hop = 0; hop < 6; hop++) {
      HttpURLConnection c = (HttpURLConnection) (door == 0 ? url.openConnection() : url.openConnection(new java.net.Proxy(java.net.Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", door))));
      try {
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(wait);
        c.setReadTimeout(90_000);
        if (hop == 0) {
          c.setRequestMethod("POST");
          c.setDoOutput(true);
          c.setRequestProperty("Content-Type", type);
          c.setFixedLengthStreamingMode(body.length);
          c.getOutputStream().write(body);
        }
        int s = c.getResponseCode();
        if (s >= 301 && s <= 308 && s != 304 && c.getHeaderField("Location") != null) {
          url = new URL(url, c.getHeaderField("Location"));
          if (!url.getProtocol().equals("https") && !Net.check) throw new IOException("Unexpected address");
          continue;
        }
        try (InputStream in = s < 400 ? c.getInputStream() : c.getErrorStream()) {
          ByteArrayOutputStream out = new ByteArrayOutputStream();
          byte[] b = new byte[8192];
          for (int n; in != null && (n = in.read(b)) > 0 && out.size() < 2_000_000; ) out.write(b, 0, n);
          return new Answer(s, out.toString("UTF-8"));
        }
      } finally {
        c.disconnect();
      }
    }
    throw new IOException("Too many turns");
  }
}
