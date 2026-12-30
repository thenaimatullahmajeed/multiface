package com.naimat.multiface.save;

import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Keeps the office's Google Sheet up to date through its own script: every post with its time,
 * its link and where it stands. What could not be sent waits and goes with the next one.
 */
final class Sheet {
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
  private static final int MANY = 100;
  private final Pilot pilot;
  private final Wire wire;
  private final Handler main = new Handler(Looper.getMainLooper());
  private boolean busy;
  private long next;
  private int fails;
  /** What was sent of offices and plan the last time. */
  private String told = "";
  private long at;
  private String error = "";
  /** The version of the script behind the link; 0 until it said so. */
  private int version;
  static final int SCRIPT = 3;
  private long beatAt;
  private String beaten = "";

  Sheet(Pilot pilot, Wire wire) {
    this.pilot = pilot;
    this.wire = wire;
    version = wire.has("script") ? Integer.parseInt(wire.get("script").replaceAll("\\D", "0")) : 0;
  }

  /** Knows the new words and watches the phone. */
  boolean young() {
    return version >= SCRIPT;
  }

  private void script(int n) {
    if (n <= 0 || n == version) return;
    boolean grown = version < SCRIPT && n >= SCRIPT;
    version = n;
    wire.put("script", "" + n);
    // The older one did not know every word: all of it goes there once more.
    if (grown) again();
  }

  private void again() {
    told = "";
    next = 0;
    pilot.store().edit(d -> {
      for (JSONObject p : pilot.posts.all()) p.remove("told");
    });
  }

  /**
   * A sign of life every ten minutes. When none comes for an hour, the script itself says so on
   * Telegram, for a phone that is off cannot. When the work is stopped on purpose, it is told.
   */
  void beat(long now) {
    if (busy || !young() || !wire.has("bot") || !wire.has("chat")) return;
    boolean on = pilot.on() && !pilot.app.getSharedPreferences("auto", 0).getBoolean("paused", false) && !pilot.store().setting("gramOff").equals("0");
    String mine = on + wire.get("chat");
    if (now - beatAt < (Net.check ? 8000 : 10 * 60_000L) && mine.equals(beaten) || !on && mine.equals(beaten)) return;
    beatAt = now;
    try {
      JSONObject b = new JSONObject().put("on", on).put("token", wire.get("bot")).put("chat", wire.get("chat")).put("line", pilot.inLine());
      quiet(new JSONObject().put("beat", b), ok -> {
        if (ok) beaten = mine;
      });
    } catch (JSONException e) {
      android.util.Log.w("MultiFaceSave", "beat", e);
    }
  }

  /** Says something beside the posts; whether it worked is nobody's trouble. */
  private void quiet(JSONObject o, Consumer<Boolean> then) {
    String link = wire.get("sheet");
    if (!fits(link)) return;
    Wire.line.execute(() -> {
      boolean ok = false;
      try {
        ok = new JSONObject(Wire.post(link, o.toString(), 0, 20_000).text()).optBoolean("ok");
      } catch (IOException | JSONException e) {
        // The next one comes in some minutes.
      }
      boolean good = ok;
      main.post(() -> then.accept(good));
    });
  }

  static boolean fits(String link) {
    return link.matches("https://script\\.google\\.com/(a/)?macros/([\\w.-]+/)?s/[\\w-]{20,200}/exec") || Net.check && link.startsWith("http://");
  }

  void soon() {
    if (!busy && fails == 0) next = 0;
  }

  private static String mark(JSONObject p) {
    return p.optString("stand") + "|" + p.optString("link") + "|" + p.optString("claim").length() + "|" + p.optString("why").hashCode() + "|" + p.optLong("at");
  }

  void step(long now) {
    beat(now);
    if (busy || now < next || !wire.has("sheet")) return;
    next = now + (Net.check ? 4000 : 30_000);
    try {
      List<JSONObject> fresh = new ArrayList<>();
      for (JSONObject p : pilot.posts.all()) {
        if (fresh.size() < MANY && !p.optString("office").isEmpty() && !p.optString("stand").isEmpty() && !p.optString("told").equals(mark(p)) && pilot.office(p.optString("office")) != null) fresh.add(p);
      }
      JSONObject frame = frame(now);
      String mine = frame.toString();
      if (fresh.isEmpty() && mine.equals(told)) return;
      JSONArray rows = new JSONArray();
      List<String> marks = new ArrayList<>();
      for (JSONObject p : fresh) {
        rows.put(row(p));
        marks.add(mark(p));
      }
      frame.put("posts", rows);
      send(frame, r -> {
        if (!error.isEmpty()) return;
        told = mine;
        pilot.store().edit(d -> {
          for (int i = 0; i < fresh.size(); i++) fresh.get(i).put("told", marks.get(i));
        });
        if (fresh.size() == MANY) next = 0;
      });
    } catch (JSONException e) {
      android.util.Log.w("MultiFaceSave", "sheet", e);
    }
  }

  private JSONObject frame(long now) throws JSONException {
    ZoneId z = ZoneId.systemDefault();
    String today = LocalDate.now(z).toString();
    JSONArray offices = new JSONArray();
    JSONArray plan = new JSONArray();
    for (JSONObject o : pilot.offices()) {
      String name = o.optString("name");
      offices.put(new JSONObject().put("id", o.optString("id")).put("name", name).put("since", o.optLong("since") > 0 ? day(o.optLong("since"), z) : today));
      if (!o.optBoolean("auto")) continue;
      JSONObject p = new JSONObject().put("day", today).put("office", name);
      for (String to : Sites.ALL) p.put(to, o.optString(to).isEmpty() || Rounds.gone(o, to) ? 0 : pilot.per(o, to));
      plan.put(p);
    }
    return new JSONObject().put("zone", z.getId()).put("offices", offices).put("plan", plan);
  }

  private static String day(long at, ZoneId z) {
    return Instant.ofEpochMilli(at).atZone(z).toLocalDate().toString();
  }

  private JSONObject row(JSONObject p) throws JSONException {
    ZoneId z = ZoneId.systemDefault();
    String stand = p.optString("stand");
    JSONObject r = new JSONObject()
        .put("id", Integer.toHexString((p.optString("post") + "|" + p.optString("office") + "|" + p.optString("to")).hashCode()) + "-" + p.optString("office").hashCode() % 9973 + p.optString("to"))
        .put("day", day(p.optLong("at"), z)).put("time", TIME.format(Instant.ofEpochMilli(p.optLong("at")).atZone(z)))
        .put("office", pilot.office(p.optString("office")).optString("name")).put("site", p.optString("to")).put("kind", p.optBoolean("pictures") ? "pictures" : "video")
        .put("title", p.optString("title")).put("link", p.optString("link")).put("state", stand.equals("unseen") ? "missing" : stand.equals("again") ? "waiting" : stand);
    if (p.optLong("seen") > 0) r.put("seen", day(p.optLong("seen"), z) + " " + TIME.format(Instant.ofEpochMilli(p.optLong("seen")).atZone(z)));
    String why = p.optString("why");
    if (stand.equals("confirmed")) why = "";
    if (stand.equals("unseen") && why.isEmpty()) why = "The list could not be read";
    return r.put("note", (p.optString("claim").isEmpty() ? "" : "Claimed content. ") + why);
  }

  private void send(JSONObject o, Consumer<JSONObject> then) {
    String link = wire.get("sheet");
    if (!fits(link)) return;
    busy = true;
    Wire.line.execute(() -> {
      String wrong = "";
      JSONObject r = new JSONObject();
      try {
        Wire.Answer a = Wire.post(link, o.toString(), 0, 20_000);
        if (a.text().trim().startsWith("{")) {
          r = new JSONObject(a.text());
          int n = r.optInt("version");
          if (r.optBoolean("ok") && n > 0) main.post(() -> script(n));
          if (!r.optBoolean("ok")) wrong = "The Sheet says: " + r.optString("error");
        } else wrong = a.status() == 404 ? "This link leads nowhere. Copy it once more from Deploy." : "Google asks for a sign-in. In Deploy choose: Execute as Me, access Anyone.";
      } catch (IOException e) {
        wrong = "No connection to Google";
      } catch (JSONException e) {
        wrong = "The answer was not understood";
      }
      String bad = wrong;
      JSONObject got = r;
      main.post(() -> {
        busy = false;
        error = bad;
        long now = System.currentTimeMillis();
        if (bad.isEmpty()) {
          at = now;
          fails = 0;
        } else next = now + (Net.check ? 5000 : Math.min(60, 1 << Math.min(6, ++fails)) * 60_000L);
        then.accept(got);
        pilot.changed();
      });
    });
  }

  /** Takes the link and says hello; everything known goes there afterwards by itself. */
  void test(Consumer<JSONObject> then) {
    if (busy) {
      main.postDelayed(() -> test(then), 1500);
      return;
    }
    try {
      told = "";
      fails = 0;
      send(frame(System.currentTimeMillis()), r -> {
        try {
          then.accept(new JSONObject().put("ok", error.isEmpty()).put("why", error).put("version", r.optInt("version")));
        } catch (JSONException e) {
          return;
        }
        if (error.isEmpty()) next = 0;
        pilot.tick();
      });
    } catch (JSONException e) {
      busy = false;
    }
  }

  /** Another Sheet: it gets everything from the start. */
  void anew() {
    error = "";
    at = 0;
    fails = 0;
    version = 0;
    beaten = "";
    wire.put("script", "");
    again();
  }

  JSONObject view() throws JSONException {
    int wait = 0;
    if (wire.has("sheet")) for (JSONObject p : pilot.posts.all()) if (!p.optString("office").isEmpty() && !p.optString("stand").isEmpty() && !p.optString("told").equals(mark(p)) && pilot.office(p.optString("office")) != null) wait++;
    return new JSONObject().put("on", wire.has("sheet")).put("at", at).put("error", error).put("wait", wait).put("version", version).put("old", wire.has("sheet") && version > 0 && !young());
  }
}
