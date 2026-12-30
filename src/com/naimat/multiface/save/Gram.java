package com.naimat.multiface.save;

import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Tells the office on Telegram, through its own bot, what was confirmed and what needs a hand.
 * Where Telegram is closed, the message goes through the office's own proxy or through the script
 * of its Google Sheet. Nothing is read from the chat but where to write to.
 */
final class Gram {
  private static Gram me;
  static String base = "https://api.telegram.org";
  private static final int MOST = 60;
  private final Pilot pilot;
  private final Wire wire;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final List<String> line = new ArrayList<>();
  private final Map<String, Long> said = new HashMap<>();
  /** The way that worked last: door, open or sheet. */
  private String way = "";
  private boolean busy;
  private long next;
  private int fails;
  private String error = "";
  private long at;
  /** Files on their way: the nightly backup and the reports of the week. They lie here until Telegram has them. */
  private final java.io.File parcels;
  private long later;
  private int missed;
  private boolean old;

  Gram(Pilot pilot, Wire wire) {
    this.pilot = pilot;
    this.wire = wire;
    me = this;
    parcels = new java.io.File(pilot.app.getFilesDir(), "parcels");
    try {
      JSONArray a = new JSONArray(wire.has("line") ? wire.get("line") : "[]");
      for (int i = 0; i < a.length(); i++) line.add(a.optString(i));
    } catch (JSONException e) {
      line.clear();
    }
  }

  static boolean fits(String token) {
    return token.matches("\\d{6,14}:[\\w-]{30,60}");
  }

  private boolean on(String what) {
    return wire.has("bot") && wire.has("chat") && !pilot.store().setting(what).equals("0");
  }

  /** Something needs a member; said wherever the app calls one. */
  static void trouble(String title, String text) {
    Gram g = me;
    if (g == null || !g.on("gramBad")) return;
    g.main.post(() -> {
      long now = System.currentTimeMillis();
      Long was = g.said.get(title);
      if (was != null && now - was < 6 * 3600_000L) return;
      g.said.put(title, now);
      g.say("⚠️ " + title + "\n" + text);
    });
  }

  void done(String office, String site, String title, String link, String more) {
    if (on("gramDone")) say("✅ " + office + ", " + site + "\n" + title + (more.isEmpty() ? "" : "\n" + more) + (link.isEmpty() ? "" : "\n" + link));
  }

  /** A video that is on YouTube already was left out. */
  void left(String office, String title, String why, String link) {
    if (on("gramDone")) say("⏭ " + office + ": left out\n" + title + "\n" + why + "\n" + link);
  }

  // --------------------------------------------------------------- the files

  /** A group is no place for a file with sign-ins, even a locked one. */
  boolean own() {
    return wire.has("bot") && wire.has("chat") && !wire.get("chat").startsWith("-");
  }

  /** Lays a file down for the next moment with a connection. An older backup gives way to the newer one. */
  void parcel(String name, byte[] b, String words) throws IOException {
    parcels.mkdirs();
    if (name.endsWith(".mfb")) for (java.io.File f : waiting()) if (f.getName().endsWith(".mfb")) drop(f);
    java.io.File f = new java.io.File(parcels, System.currentTimeMillis() + "_" + name);
    java.nio.file.Files.write(new java.io.File(f.getPath() + ".words").toPath(), words.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    java.io.File part = new java.io.File(f.getPath() + ".part");
    java.nio.file.Files.write(part.toPath(), b);
    if (!part.renameTo(f)) throw new IOException("Not kept");
    main.post(() -> {
      later = 0;
      missed = 0;
    });
  }

  private List<java.io.File> waiting() {
    List<java.io.File> out = new ArrayList<>();
    java.io.File[] all = parcels.listFiles();
    if (all != null) for (java.io.File f : all) if (!f.getName().matches(".*\\.(words|part)")) out.add(f);
    out.sort(java.util.Comparator.comparing(java.io.File::getName));
    return out;
  }

  private static void drop(java.io.File f) {
    f.delete();
    new java.io.File(f.getPath() + ".words").delete();
  }

  /** True when a backup still waits to be sent. */
  boolean holds() {
    for (java.io.File f : waiting()) if (f.getName().endsWith(".mfb")) return true;
    return false;
  }

  private void ship(long now) {
    if (busy || now < later || !own()) return;
    List<java.io.File> all = waiting();
    if (all.isEmpty()) return;
    java.io.File f = all.get(0);
    String name = f.getName().replaceFirst("^\\d+_", "");
    byte[] b;
    String words;
    try {
      b = java.nio.file.Files.readAllBytes(f.toPath());
      words = new String(java.nio.file.Files.readAllBytes(new java.io.File(f.getPath() + ".words").toPath()), java.nio.charset.StandardCharsets.UTF_8);
    } catch (IOException e) {
      drop(f);
      return;
    }
    boolean picture = name.endsWith(".png");
    try {
      call(picture ? "sendPhoto" : "sendDocument", new JSONObject().put("chat_id", wire.get("chat")).put("caption", words), new Parcel(picture ? "photo" : "document", name, picture ? "image/png" : "application/octet-stream", b), r -> {
        long then = System.currentTimeMillis();
        if (r.optBoolean("ok")) {
          drop(f);
          missed = 0;
          at = then;
          if (!picture) pilot.vaultSent(name);
        } else {
          // Never given up: the next try comes later and later, at most every hour.
          later = then + (Net.check ? 6000 : Math.min(60, 5 << Math.min(4, missed++)) * 60_000L);
          if (r.optInt("error_code") == 400 && picture) drop(f);
        }
      });
    } catch (JSONException e) {
      drop(f);
    }
  }

  private record Parcel(String field, String name, String type, byte[] bytes) {}

  /** What still needs a hand is said again every hour, until it is done. */
  private void nag(long now) {
    android.content.SharedPreferences p = pilot.app.getSharedPreferences("copy", 0);
    List<String> open = pilot.needs(now);
    long was = p.getLong("nagAt", 0);
    if (open.isEmpty() || was == 0) {
      if (now - was > 60_000) p.edit().putLong("nagAt", now).apply();
      return;
    }
    if (now - was < (Net.check ? 45_000 : 3600_000L) || !on("gramBad")) return;
    p.edit().putLong("nagAt", now).apply();
    StringBuilder t = new StringBuilder("⏰ ").append(open.size() == 1 ? "1 thing still needs you" : open.size() + " things still need you").append(":");
    for (int i = 0; i < open.size() && i < 12; i++) t.append("\n• ").append(open.get(i));
    if (open.size() > 12) t.append("\nand ").append(open.size() - 12).append(" more");
    say(t.append("\nEverything else goes on.").toString());
  }

  private void say(String text) {
    line.add(text.length() > 900 ? text.substring(0, 900) : text);
    while (line.size() > MOST) line.remove(0);
    keep();
  }

  private void keep() {
    wire.put("line", line.isEmpty() ? "" : new JSONArray(line).toString());
  }

  void step(long now) {
    if (!wire.has("bot") || !wire.has("chat")) return;
    evening();
    nag(now);
    if (busy) return;
    if (line.isEmpty() || now < next) {
      ship(now);
      return;
    }
    // Several at once go in one message: Telegram slows down whoever sends too many.
    StringBuilder all = new StringBuilder();
    int n = 0;
    while (n < line.size() && all.length() + line.get(n).length() < 3500) all.append(n == 0 ? "" : "\n\n").append(line.get(n++));
    int sent = n;
    next = now + (Net.check ? 3000 : 15_000);
    try {
      call("sendMessage", new JSONObject().put("chat_id", wire.get("chat")).put("text", all.toString()).put("disable_web_page_preview", true), r -> {
        long then = System.currentTimeMillis();
        if (r.optBoolean("ok")) {
          line.subList(0, Math.min(sent, line.size())).clear();
          keep();
          at = then;
          fails = 0;
        } else next = then + (Net.check ? 5000 : Math.max(r.optJSONObject("parameters") == null ? 0 : r.optJSONObject("parameters").optInt("retry_after"), 60 * Math.min(60, 1 << Math.min(6, fails++))) * 1000L);
      });
    } catch (JSONException e) {
      line.clear();
    }
  }

  /** Once a day, in the evening, how the day went. */
  private void evening() {
    String today = LocalDate.now().toString();
    if (LocalTime.now().getHour() < 21 || !on("gramDay") || wire.get("day").equals(today)) return;
    wire.put("day", today);
    say(pilot.today());
  }

  // --------------------------------------------------------------- the ways

  private void call(String method, JSONObject body, Consumer<JSONObject> then) {
    call(method, body, null, then);
  }

  private void call(String method, JSONObject body, Parcel file, Consumer<JSONObject> then) {
    busy = true;
    String token = wire.get("bot"), sheet = wire.get("sheet");
    Proxy door = wire.has("door") ? Proxy.read(wire.get("door")) : null;
    List<String> ways = new ArrayList<>();
    if (door != null) ways.add("door");
    ways.add("open");
    if (Sheet.fits(sheet)) ways.add("sheet");
    if (ways.remove(way)) ways.add(0, way);
    Wire.line.execute(() -> {
      JSONObject got = null;
      String good = "";
      String wrong = "";
      boolean stale = false;
      for (String w : ways) {
        Bridge b = null;
        try {
          Wire.Answer a;
          String url = base + "/bot" + token + "/" + method;
          if (w.equals("sheet")) {
            JSONObject g = new JSONObject().put("token", token).put("method", method).put("body", body);
            if (file != null) g.put("file", new JSONObject().put("field", file.field()).put("name", file.name()).put("type", file.type()).put("data", android.util.Base64.encodeToString(file.bytes(), android.util.Base64.NO_WRAP)));
            a = Wire.post(sheet, new JSONObject().put("gram", g).toString(), 0, 20_000);
            JSONObject o = new JSONObject(a.text());
            if (!o.has("gram")) {
              stale |= file != null;
              wrong = o.optString("error").contains("permission") || o.optString("error").contains("UrlFetchApp") ? "The script of the Sheet is not allowed to send yet. Run \"allow\" there once." : "The script of the Sheet is an old one. Paste the new one.";
              continue;
            }
            got = new JSONObject(o.getString("gram"));
          } else {
            if (w.equals("door")) b = new Bridge(door);
            int port = b == null ? 0 : b.port();
            a = file == null ? Wire.post(url, body.toString(), port, 9_000) : Wire.form(url, body, file.field(), file.name(), file.type(), file.bytes(), port);
            got = new JSONObject(a.text());
          }
          good = w;
          break;
        } catch (IOException | JSONException | RuntimeException e) {
          if (wrong.isEmpty()) wrong = Sheet.fits(sheet) ? "Telegram was not reached" : "Telegram is closed here. Connect the Google Sheet, then it goes through Google, or give it a proxy.";
        } finally {
          if (b != null) b.close();
        }
      }
      JSONObject r = got == null ? new JSONObject() : got;
      boolean aged = stale && got == null;
      String w = good, bad = got == null ? wrong : got.optBoolean("ok") ? "" : got.optInt("error_code") == 401 || got.optInt("error_code") == 404 ? "This token is not right. Copy it once more from BotFather." : got.optInt("error_code") == 403 ? "The bot was blocked in Telegram. Press Start there again." : "Telegram says: " + got.optString("description");
      main.post(() -> {
        busy = false;
        if (!w.isEmpty()) way = w;
        if (file != null) old = aged;
        error = bad;
        then.accept(r);
        pilot.changed();
      });
    });
  }

  /** Who the bot is, who wrote to it last, and a first hello. */
  void test(Consumer<JSONObject> then) {
    if (busy) {
      main.postDelayed(() -> test(then), 1500);
      return;
    }
    fails = 0;
    call("getMe", new JSONObject(), who -> {
      if (!who.optBoolean("ok")) {
        answer(then, false, error, "");
        return;
      }
      String bot = who.optJSONObject("result") == null ? "" : who.optJSONObject("result").optString("username");
      wire.put("botName", bot);
      call("getUpdates", new JSONObject(), up -> {
        JSONArray a = up.optJSONArray("result");
        for (int i = a == null ? -1 : a.length() - 1; i >= 0; i--) {
          JSONObject u = a.optJSONObject(i), m = u == null ? null : u.has("message") ? u.optJSONObject("message") : u.has("my_chat_member") ? u.optJSONObject("my_chat_member") : u.optJSONObject("channel_post");
          JSONObject c = m == null ? null : m.optJSONObject("chat");
          if (c == null) continue;
          wire.put("chat", c.optString("id"));
          wire.put("chatName", c.optString("title", (c.optString("first_name") + " " + c.optString("last_name")).trim()));
          break;
        }
        if (!wire.has("chat")) {
          answer(then, false, "Open @" + bot + " in Telegram, press Start, then Test again.", bot);
          return;
        }
        try {
          call("sendMessage", new JSONObject().put("chat_id", wire.get("chat")).put("text", "MultiFace is connected. Confirmed posts, problems, the day's summary and the locked backup come here."), r -> answer(then, r.optBoolean("ok"), error, bot));
        } catch (JSONException e) {
          answer(then, false, "That did not work.", bot);
        }
      });
    });
  }

  private void answer(Consumer<JSONObject> then, boolean ok, String why, String bot) {
    try {
      if (ok) at = System.currentTimeMillis();
      then.accept(new JSONObject().put("ok", ok).put("why", why).put("bot", bot));
    } catch (JSONException e) {
      android.util.Log.w("MultiFaceSave", "gram", e);
    }
  }

  /** Another bot: the chat is looked for anew. */
  void anew() {
    for (String k : new String[] {"chat", "chatName", "botName", "line"}) wire.put(k, "");
    line.clear();
    error = "";
    way = "";
    at = 0;
    fails = 0;
  }

  JSONObject view() throws JSONException {
    return new JSONObject().put("on", wire.has("bot")).put("bot", wire.get("botName")).put("chat", wire.has("chat")).put("name", wire.get("chatName")).put("door", wire.has("door")).put("way", way).put("at", at).put("error", error).put("wait", line.size()).put("own", own()).put("files", waiting().size()).put("old", old);
  }
}
