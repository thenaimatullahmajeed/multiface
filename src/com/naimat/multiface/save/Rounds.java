package com.naimat.multiface.save;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.RemoteException;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Posts inside the app. Each office takes one video to its sites, one after the
 * other; several offices do so at the same time, never two in the same office.
 * What goes wrong stays with the one account it happened to.
 */
final class Rounds {
  static final String IN = "in";
  private static final long MINUTE = 60_000L;

  static final class Run {
    final String office;
    final String entry;
    final List<String> sites;
    final boolean auto;
    final boolean pictures;
    final long since = System.currentTimeMillis();
    final Map<String, String> state = new HashMap<>();
    int at = -1;
    int no;
    boolean pressed;
    String text = "Starting";
    long heard = System.currentTimeMillis();

    Run(String office, String entry, List<String> sites, boolean auto, boolean pictures) {
      this.pictures = pictures;
      this.office = office;
      this.entry = entry;
      this.sites = sites;
      this.auto = auto;
    }

    String to() {
      return at < 0 || at >= sites.size() ? "" : sites.get(at);
    }
  }

  private final Pilot pilot;
  private final Store store;
  private final Context app;
  private final Handler main = new Handler(Looper.getMainLooper());
  /** By group: an office and its further accounts share one internet and one place at work. */
  final Map<String, Run> runs = new LinkedHashMap<>();
  /** The office that a person has open right now. */
  String person = "";
  private String wrote = "";
  /** Only a test phone: where its copies of the sites are. */
  static String test = "";
  /** What the screen or the backup waits for. */
  private final Map<String, java.util.function.Consumer<String>> waits = new HashMap<>();
  private boolean first = true;

  Rounds(Pilot pilot, Store store, Context app) {
    this.pilot = pilot;
    this.store = store;
    this.app = app;
  }

  // --------------------------------------------------------- what an office is

  static boolean in(JSONObject o, String to) {
    return IN.equals(o.optString(to));
  }

  static boolean any(JSONObject o) {
    return in(o, "fb") || in(o, "yt") || in(o, "tt");
  }

  static String group(JSONObject o) {
    return o.optString("parent").isEmpty() ? o.optString("id") : o.optString("parent");
  }

  /** The sites of an office in the order it wants, without those it switched off. */
  static List<String> sites(JSONObject o) {
    List<String> out = new ArrayList<>();
    JSONArray order = o.optJSONArray("order");
    for (int i = 0; order != null && i < order.length(); i++) if (Sites.ALL.contains(order.optString(i)) && !out.contains(order.optString(i))) out.add(order.optString(i));
    for (String to : Sites.ALL) if (!out.contains(to)) out.add(to);
    JSONObject off = o.optJSONObject("off");
    out.removeIf(to -> !in(o, to) || gone(o, to) || off != null && off.optBoolean(to));
    return out;
  }

  /** The office does not have this site: a member took it out. */
  static boolean gone(JSONObject o, String to) {
    JSONObject g = o.optJSONObject("gone");
    return g != null && g.optBoolean(to);
  }

  /** Its internet: an account that was added to an office uses the office's own, unless it has another one. */
  JSONObject room(JSONObject o) {
    JSONObject r = o.optJSONObject("room");
    if (r == null && !o.optString("parent").isEmpty()) {
      JSONObject p = pilot.office(o.optString("parent"));
      if (p != null) r = p.optJSONObject("room");
    }
    return r;
  }

  ZoneId zone(JSONObject o) {
    JSONObject r = room(o);
    return Day.zone(r == null ? "" : r.optString("zone"));
  }

  int gap() {
    return Math.max(1, number("gap", 2)) * 60;
  }

  private int number(String name, int none) {
    try {
      return Integer.parseInt(store.setting(name));
    } catch (NumberFormatException e) {
      return none;
    }
  }

  /** Videos a day: what the member wants; only the first days of a new account are slower. */
  int per(JSONObject o, long now) {
    int want = o.has("inDay") ? o.optInt("inDay") : Math.max(o.optInt("fbDay", 2), Math.max(o.optInt("ytDay", 2), o.optInt("ttDay", 2)));
    return Math.min(want, Day.warm(o.optLong("since"), !o.optString("age").equals("long"), now, zone(o)));
  }

  /** Posts with pictures a day, beside the videos; the care for the account holds for them too. */
  int pics(JSONObject o, long now) {
    if (!in(o, "fb") || !pilot.takes(o, true)) return 0;
    return Math.min(o.optInt("pics", 1), Day.warm(o.optLong("since"), !o.optString("age").equals("long"), now, zone(o)));
  }

  int when(JSONObject o) {
    return store.setting("asleep").equals("1") ? Day.ALWAYS : o.optInt("when", 7);
  }

  List<Long> did(JSONObject o) {
    return did(o, false);
  }

  private static String log(boolean pictures) {
    return pictures ? "didPics" : "did";
  }

  List<Long> did(JSONObject o, boolean pictures) {
    List<Long> out = new ArrayList<>();
    JSONArray a = o.optJSONArray(log(pictures));
    for (int i = 0; a != null && i < a.length(); i++) out.add(a.optLong(i));
    return out;
  }

  /** Facebook needs the name of the Page, YouTube the answer about kids; until then the other sites go on alone. */
  static boolean ready(JSONObject o, String to) {
    return !(to.equals("fb") && o.optString("page").isBlank() || to.equals("yt") && o.optString("kids").isEmpty());
  }

  /** The first video that can start this moment; one whose only site has to wait does not hold up the others. */
  private JSONObject first(JSONObject o, long now, boolean pictures) {
    for (JSONObject e : line(o, now)) if (Pilot.pictures(e) == pictures && !open(o, e, now).isEmpty() && pilot.twins.free(o, e, now)) return e;
    return null;
  }

  /** 0 when the next video, or the next post with pictures, may start now. The two keep an hour between them. */
  private long due(JSONObject o, JSONObject e, long now) {
    boolean p = Pilot.pictures(e);
    int per = p ? pics(o, now) : per(o, now);
    List<Long> other = did(o, !p);
    if (per <= 0 || !other.isEmpty() && now - other.get(other.size() - 1) < Math.min(60, gap()) * MINUTE) return -1;
    return Day.due(now, zone(o), per, when(o), gap(), o.optString("id") + (p ? "p" : ""), did(o, p), pilot.young(e, now));
  }

  /** The videos of an office in their order; each one still has a site to go to. */
  List<JSONObject> line(JSONObject o, long now) {
    Map<String, JSONObject> all = new LinkedHashMap<>();
    for (String to : sites(o)) if (ready(o, to) && !pilot.held(o, to, now)) for (JSONObject e : pilot.line(o, to)) all.putIfAbsent(e.optString("id"), e);
    List<JSONObject> out = new ArrayList<>(all.values());
    pilot.sort(out, o.optString("id"));
    return out;
  }

  /** Where this video still has to go, in the order of the office. */
  List<String> open(JSONObject o, JSONObject e, long now) {
    List<String> out = new ArrayList<>();
    for (String to : sites(o)) {
      if (!ready(o, to) || pilot.held(o, to, now) || pilot.waits(o, to) > now || pilot.siteRests(to, now)) continue;
      // The very first post of a new account is looked for on the account before a second one goes there.
      if (!o.optString("age").equals("long") && pilot.posts.open(o.optString("id"), to)) continue;
      if (pilot.line(o, to).contains(e)) out.add(to);
    }
    return out;
  }

  /** The coming videos of all offices with the time each one starts. */
  List<Plan.Slot> slots(long now, int max) {
    List<Plan.Slot> out = new ArrayList<>();
    for (JSONObject o : pilot.offices()) {
      if (!works(o)) continue;
      List<JSONObject> all = line(o, now);
      Run r = runs.get(group(o));
      if (r != null && r.office.equals(o.optString("id"))) all.removeIf(e -> e.optString("id").equals(r.entry));
      for (boolean p : new boolean[] {false, true}) {
        List<JSONObject> line = new ArrayList<>(all);
        line.removeIf(e -> Pilot.pictures(e) != p);
        if (line.isEmpty()) continue;
        int fresh = 0;
        while (fresh < line.size() && pilot.young(line.get(fresh), now)) fresh++;
        List<Long> at = Day.forecast(now, zone(o), t -> p ? pics(o, t) : per(o, t), when(o), gap(), o.optString("id") + (p ? "p" : ""), did(o, p), fresh, Math.min(max, line.size()));
        for (int i = 0; i < at.size(); i++) {
          JSONObject e = line.get(i);
          for (String to : sites(o)) if ((!p || to.equals("fb")) && ready(o, to) && !pilot.held(o, to, now) && !pilot.done(o, to, e.optString("post"))) out.add(new Plan.Slot(o.optString("id") + "|" + to, e.optString("id"), at.get(i)));
        }
      }
    }
    out.sort((a, b) -> Long.compare(a.at(), b.at()));
    return out;
  }

  static boolean works(JSONObject o) {
    return o.optBoolean("auto") && o.optBoolean("started") && !o.optBoolean("paused") && !sites(o).isEmpty();
  }

  // ------------------------------------------------------------- how many

  int wanted() {
    return Math.max(1, number("work", 2));
  }

  /** What this phone is good for, by its memory. */
  int fits() {
    long ram = memory().totalMem;
    return ram < 5_000_000_000L ? 2 : ram < 9_500_000_000L ? 5 : 8;
  }

  private ActivityManager.MemoryInfo memory() {
    ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
    app.getSystemService(ActivityManager.class).getMemoryInfo(m);
    return m;
  }

  private int heat() {
    Intent b = app.registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    return b == null ? 0 : b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10;
  }

  /** Why fewer offices work at the same time than the member set; "" when nothing holds them back. */
  String brake() {
    ActivityManager.MemoryInfo m = memory();
    if (m.lowMemory || m.availMem < 450_000_000L) return "ram";
    int hot = app.getSystemService(PowerManager.class).getCurrentThermalStatus();
    if (hot >= PowerManager.THERMAL_STATUS_SEVERE || heat() >= 46) return "hot";
    if (hot >= PowerManager.THERMAL_STATUS_MODERATE || heat() >= 43) return "warm";
    return "";
  }

  int allowed() {
    return switch (brake()) {
      case "ram", "hot" -> 1;
      case "warm" -> Math.max(1, wanted() / 2);
      default -> wanted();
    };
  }

  // ------------------------------------------------------------- the rounds

  /** Starts what is due: first what a member wants now, then new videos, then who waits longest. */
  void step(long now, boolean on) throws JSONException {
    if (first) after(now);
    // An engine that says nothing at all any more is closed; what ran in it is looked at one by one.
    for (Run r : runs.values()) if (now - r.heard > (r.text.equals("Starting") ? 3 : 16) * MINUTE) {
      android.util.Log.w("MultiFacePost", "silent engine");
      List<ActivityManager.RunningAppProcessInfo> own = app.getSystemService(ActivityManager.class).getRunningAppProcesses();
      if (own != null) for (ActivityManager.RunningAppProcessInfo p : own) if (p.processName.endsWith(":web")) android.os.Process.killProcess(p.pid);
      lost();
      break;
    }
    if (app.getSharedPreferences("auto", 0).getBoolean("paused", false) || !pilot.online()) return;
    JSONArray force = Store.list(store.live(), "force");
    for (int i = 0; i < force.length(); i++) {
      JSONObject f = force.getJSONObject(i);
      JSONObject o = pilot.office(f.optString("office"));
      if (o == null || !in(o, f.optString("to")) || busy(o)) continue;
      int at = i--;
      store.edit(d -> Store.list(d, "force").remove(at));
      start(o, store.entry(f.optString("entry")), List.of(f.optString("to")), false);
    }
    if (!on || store.live().optLong("rest") > now) return;
    int room = allowed() - runs.size();
    while (room-- > 0) {
      JSONObject best = null;
      JSONObject what = null;
      long rank = Long.MAX_VALUE;
      for (JSONObject o : pilot.offices()) {
        if (!works(o) || busy(o) || o.optLong("later") > now) continue;
        for (boolean p : new boolean[] {false, true}) {
          JSONObject e = first(o, now, p);
          if (e == null || due(o, e, now) != 0) continue;
          List<Long> did = did(o, p);
          long r = (did.isEmpty() ? 0 : did.get(did.size() - 1)) - (pilot.young(e, now) ? Plan.DAY * 365 : 0);
          if (r < rank) {
            rank = r;
            best = o;
            what = e;
          }
        }
      }
      if (best == null) return;
      start(best, what, open(best, what, now), true);
    }
  }

  /** At work already, or a person is in there. */
  boolean busy(JSONObject o) {
    if (runs.containsKey(group(o)) || pilot.errands.in(group(o))) return true;
    JSONObject p = person.isEmpty() ? null : pilot.office(person);
    return p != null && group(p).equals(group(o));
  }

  private void start(JSONObject o, JSONObject e, List<String> sites, boolean auto) {
    if (e == null || sites.isEmpty()) return;
    String id = o.optString("id");
    if (room(o) == null) {
      for (String to : sites) pilot.hold(id + "|" + to, "gone", "It has no internet of its own yet");
      return;
    }
    if (!pilot.readable(e)) {
      pilot.lostFile(e);
      return;
    }
    Run r = new Run(id, e.optString("id"), new ArrayList<>(sites), auto, Pilot.pictures(e));
    runs.put(group(o), r);
    if (auto) {
      store.edit(d -> {
        JSONArray did = Store.list(o, log(r.pictures));
        did.put(r.since);
        while (did.length() > 12) did.remove(0);
      });
    }
    next(r);
  }

  private void next(Run r) {
    JSONObject o = pilot.office(r.office);
    JSONObject e = store.entry(r.entry);
    r.at++;
    r.pressed = false;
    if (o == null || e == null || r.at >= r.sites.size()) {
      end(r);
      return;
    }
    String to = r.to();
    pilot.siteTried(to);
    String[] words = pilot.words(o, e, to);
    r.no = pilot.begun(o, e, to, words[0], r.auto);
    r.text = "Starting";
    r.heard = System.currentTimeMillis();
    r.state.put(to, "now");
    Bundle b = new Bundle();
    b.putInt("no", r.no);
    b.putString("office", r.office);
    b.putString("to", to);
    b.putString("title", words[0]);
    b.putString("caption", words[1]);
    b.putString("page", o.optString("page"));
    b.putBoolean("kids", o.optString("kids").equals("yes"));
    b.putStringArray("files", Pilot.files(e));
    b.putBoolean("pictures", r.pictures);
    write();
    ask(Web.POST, b);
    pilot.changed();
  }

  private void end(Run r) {
    runs.values().remove(r);
    boolean any = r.state.containsValue("shared") || r.state.containsValue("look");
    // Nothing went out: its place in the day is free again, and it is tried later, not at once.
    if (r.auto && !any) {
      JSONObject o = pilot.office(r.office);
      if (o != null) store.edit(d -> {
        JSONArray did = Store.list(o, log(r.pictures));
        for (int i = did.length() - 1; i >= 0; i--) if (did.optLong(i) == r.since) did.remove(i);
        o.put("later", System.currentTimeMillis() + (Net.check ? 4000 : 10 * MINUTE));
      });
    }
    pilot.changed();
    main.post(pilot::tick);
  }

  void stop(String group) {
    Run r = runs.get(group);
    if (r == null) return;
    Bundle b = new Bundle();
    b.putInt("no", r.no);
    r.sites.subList(r.at + 1, r.sites.size()).clear();
    ask(Web.STOP, b);
  }

  /** What a worker says about the site it is at. */
  private void heard(int no, String state, String text) {
    Run r = null;
    for (Run x : runs.values()) if (x.no == no) r = x;
    if (r == null) return;
    r.heard = System.currentTimeMillis();
    if (state.equals("link")) {
      pilot.posts.link(no, text);
      return;
    }
    if (state.equals("note")) {
      pilot.posts.claimed(no, text);
      return;
    }
    if (state.matches("step|publish")) {
      r.text = text;
      if (state.equals("publish")) {
        r.pressed = true;
        pilot.pressed(no);
      }
      pilot.changed();
      return;
    }
    String to = r.to();
    if (state.equals("stopped")) {
      boolean late = r.pressed;
      r.state.put(to, late ? "look" : "failed");
      pilot.finished(no, late ? "look" : "failed", late ? "The last button was already pressed." : "You stopped it. Nothing was posted.");
      next(r);
      return;
    }
    if (state.equals("proxy")) {
      // The same door leads to every site of this office: it waits as a whole, and nobody lost a try.
      r.state.put(to, "failed");
      pilot.finished(no, "wait", text);
      down(r.office, text);
      end(r);
      return;
    }
    if (state.equals("net")) {
      r.state.put(to, "failed");
      pilot.finished(no, "wait", text);
      end(r);
      return;
    }
    r.state.put(to, state);
    up(r.office);
    pilot.finished(no, state, text);
    next(r);
  }

  private void down(String office, String text) {
    JSONObject o = pilot.office(office);
    if (o == null) return;
    long now = System.currentTimeMillis();
    if (o.optLong("down") == 0) store.edit(d -> o.put("down", now).put("downWhy", text));
    else if (now - o.optLong("down") > 15 * MINUTE) Call.tell(app, "net" + office, "The internet of " + o.optString("name") + " is down", text + ". Its accounts stay closed, everything else goes on.");
  }

  private void up(String office) {
    JSONObject o = pilot.office(office);
    if (o == null || o.optLong("down") == 0) return;
    long min = Math.max(1, (System.currentTimeMillis() - o.optLong("down")) / MINUTE);
    pilot.note("The proxy of " + o.optString("name") + " was down", "For " + min + " minutes. Its accounts stayed closed, nothing went another way.");
    store.edit(d -> {
      o.remove("down");
      o.remove("downWhy");
    });
    Call.untell(app, "net" + office);
  }

  /** The app was gone in the middle of a post: what was pressed is not posted again by itself. */
  private void after(long now) throws JSONException {
    first = false;
    List<JSONObject> old = new ArrayList<>();
    for (JSONObject s : pilot.sends()) if (s.optString("state").equals("running") && s.optBoolean("in")) old.add(s);
    int pressed = 0;
    for (JSONObject s : old) {
      if (pilot.isPressed(s)) {
        pressed++;
        pilot.finished(s.optInt("no"), "look", "The phone started again right after the last press.");
      } else {
        pilot.finished(s.optInt("no"), "wait", "The phone started again");
        JSONObject o = pilot.office(s.optString("office"));
        if (o != null) store.edit(d -> {
          JSONArray did = Store.list(o, log(store.entry(s.optString("entry")) != null && Pilot.pictures(store.entry(s.optString("entry")))));
          if (did.length() > 0 && now - did.optLong(did.length() - 1) < Plan.HOUR) did.remove(did.length() - 1);
        });
      }
    }
    int[] n = {pressed, old.size() - pressed};
    if (!old.isEmpty()) store.edit(d -> Store.map(d, "boot").put("pressed", n[0]).put("again", n[1]));
  }

  // -------------------------------------------------------- the engine's side

  private Messenger door;
  private boolean binding;
  private final List<Message> queue = new ArrayList<>();
  private final Messenger ear = new Messenger(new Handler(Looper.getMainLooper(), this::hear));

  private final ServiceConnection wire =
      new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName n, IBinder b) {
          door = new Messenger(b);
          for (Message m : new ArrayList<>(queue)) send(m);
          queue.clear();
        }

        @Override
        public void onServiceDisconnected(ComponentName n) {
          lost();
        }

        @Override
        public void onBindingDied(ComponentName n) {
          lost();
        }
      };

  void ask(int what, Bundle b) {
    Message m = Message.obtain(null, what);
    m.setData(b);
    m.replyTo = ear;
    if (door != null) {
      send(m);
      return;
    }
    queue.add(m);
    if (binding) return;
    binding = app.bindService(new Intent(app, Web.class), wire, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
  }

  private void send(Message m) {
    try {
      door.send(m);
    } catch (RemoteException e) {
      android.util.Log.w("MultiFacePost", "engine", e);
    }
  }

  /** The engine's part ended by itself or Android took its memory: each running post is looked at on its own. */
  private void lost() {
    unbind();
    for (Run r : new ArrayList<>(runs.values())) {
      if (r.pressed) heard(r.no, "look", "The last button was pressed, then the page closed");
      else heard(r.no, "net", "Android took the memory, it is tried again");
    }
    person = "";
    pilot.errands.lost();
    for (String k : new ArrayList<>(waits.keySet())) answer(k, "");
  }

  private void unbind() {
    if (binding) {
      try {
        app.unbindService(wire);
      } catch (IllegalArgumentException e) {
        // Gone already.
      }
    }
    binding = false;
    door = null;
  }

  private void answer(String key, String text) {
    java.util.function.Consumer<String> c = waits.remove(key);
    if (c != null) c.accept(text);
  }

  private boolean hear(Message m) {
    Bundle b = m.getData();
    String office = b.getString("office", "");
    switch (b.getString("what", "")) {
      case "state" -> heard(b.getInt("no"), b.getString("state", ""), b.getString("text", ""));
      case "errand" -> pilot.errands.heard(b.getInt("no"), b.getString("text", "{}"));
      case "one" -> pilot.errands.one(b.getInt("no"), b.getString("text", "{}"));
      case "signed" -> signed(office, b.getString("text", "{}"));
      case "cookies" -> answer("cookies" + office, b.getString("text", ""));
      case "report" -> Report.page(app, office, b.getString("text", ""));
      case "peeked" -> {
        shots.put(office, System.currentTimeMillis());
        pilot.changed();
      }
      case "person" -> {
        person = office;
        pilot.changed();
        if (office.isEmpty()) main.post(pilot::tick);
      }
      case "bye" -> {
        if (runs.isEmpty() && pilot.errands.now == null && waits.isEmpty() && queue.isEmpty()) unbind();
      }
      default -> {}
    }
    return true;
  }

  /** Which sites of an office are signed in, as the sites' own marks in its room say. */
  private void signed(String office, String text) {
    JSONObject o = pilot.office(office);
    if (o == null) return;
    try {
      JSONObject now = new JSONObject(text);
      JSONObject was = o.optJSONObject("signed");
      if (was != null && was.toString().equals(now.toString())) return;
      store.edit(d -> o.put("signed", now));
      for (String to : Sites.ALL) {
        String k = office + "|" + to;
        if (gone(o, to)) continue;
        if (now.optBoolean(to)) {
          if (!in(o, to)) {
            // From now on this site is posted inside; the app that did it before is not asked any more.
            store.edit(d -> {
              if (!o.optString(to).isEmpty()) o.put(to + "App", o.optString(to));
              o.put(to, IN);
              if (!o.has("age") && o.optBoolean("started") && o.optBoolean("auto")) o.put("age", "long").put("since", System.currentTimeMillis());
              JSONObject l = o.optJSONObject("link");
              if (l != null) l.remove(to);
              if (l != null && l.length() == 0) o.remove("link");
              o.remove("sure");
              o.remove("wrong");
            });
          }
          if (pilot.kind(k).matches("login|check|gone")) pilot.release(office, to);
        } else if (in(o, to) && was != null && was.optBoolean(to) && pilot.kind(k).isEmpty()) pilot.hold(k, "login", Sites.NAME.get(to) + " is signed out");
      }
    } catch (JSONException e) {
      android.util.Log.w("MultiFacePost", "signed", e);
    }
    pilot.changed();
  }

  void cookies(String office, java.util.function.Consumer<String> then) {
    waits.put("cookies" + office, then);
    write();
    Bundle b = new Bundle();
    b.putString("office", office);
    ask(Web.COOKIES, b);
  }

  void put(String office, String cookies) {
    write();
    Bundle b = new Bundle();
    b.putString("office", office);
    b.putString("text", cookies);
    ask(Web.PUT, b);
  }

  void wipe(String office) {
    Bundle b = new Bundle();
    b.putString("office", office);
    ask(Web.WIPE, b);
  }

  void look() {
    write();
    ask(Web.LOOK, new Bundle());
  }

  /** Opens an office as its own browser. */
  void browse(Context from, String office, String to, String path) {
    write();
    ask(Web.HELLO, new Bundle());
    from.startActivity(new Intent(from, Browse.class).putExtra("office", office).putExtra("to", to).putExtra("path", path));
  }

  /** When the last small picture of each office at work was made. */
  private final Map<String, Long> shots = new HashMap<>();

  /** Asks for new small pictures; only the open page with all of them does this. */
  void peek() {
    if (door != null) ask(Web.PEEK, new Bundle());
  }

  /** Opens the very page on which this office is at work. */
  void watch(Context from, String office) {
    JSONObject o = pilot.office(office);
    if (o != null) from.startActivity(new Intent(from, Live.class).putExtra("office", office).putExtra("name", o.optString("name")));
  }

  /** The list of rooms for the engine's side; a proxy stands in it sealed. */
  void write() {
    JSONArray all = new JSONArray();
    try {
      for (JSONObject o : pilot.offices()) {
        JSONObject r = room(o);
        if (r == null) continue;
        all.put(new JSONObject().put("id", o.optString("id")).put("name", o.optString("name")).put("net", r.optString("net")).put("proxy", r.optString("proxy")).put("country", r.optString("country")).put("zone", r.optString("zone")).put("face", pilot.face(o)).put("names", o.optJSONObject("names")).put("mail", o.optJSONObject("mail")).put("gone", o.optJSONObject("gone")).put("test", test));
      }
    } catch (JSONException e) {
      return;
    }
    String text = all.toString();
    if (text.equals(wrote)) return;
    AtomicFile f = new AtomicFile(Rooms.file(app));
    FileOutputStream o = null;
    try {
      o = f.startWrite();
      o.write(text.getBytes(StandardCharsets.UTF_8));
      f.finishWrite(o);
      wrote = text;
    } catch (IOException e) {
      if (o != null) f.failWrite(o);
    }
  }

  // ------------------------------------------------------------- the screens

  void view(JSONObject v, long now) throws JSONException {
    JSONArray a = new JSONArray();
    for (Run r : runs.values()) {
      JSONArray s = new JSONArray();
      for (int i = 0; i < r.sites.size(); i++) s.put(new JSONArray().put(r.sites.get(i)).put(i > r.at ? "next" : r.state.getOrDefault(r.sites.get(i), "now")));
      a.put(new JSONObject().put("office", r.office).put("entry", r.entry).put("to", r.to()).put("text", r.text).put("since", r.since).put("sites", s).put("shot", shots.getOrDefault(r.office, 0L) > r.since ? shots.get(r.office) : 0));
    }
    ActivityManager.MemoryInfo m = memory();
    v.put("runs", a)
        .put("work", new JSONObject().put("want", wanted()).put("now", allowed()).put("fits", fits()).put("brake", brake()).put("free", m.availMem).put("ram", m.totalMem).put("heat", heat()))
        .put("person", person).put("loads", load(now)).put("rests", rests(now));
  }

  /** Sites that have changed their pages, since when. */
  private JSONObject rests(long now) throws JSONException {
    JSONObject out = new JSONObject();
    for (String to : Sites.ALL) if (pilot.siteSince(to) > 0) out.put(to, pilot.siteSince(to));
    return out;
  }

  /**
   * How much of its day this phone needs for all posts, by what its own posts took until now,
   * and how many offices like these still fit. An estimate; memory and heat stand beside it.
   */
  JSONObject load(long now) throws JSONException {
    double need = 0;
    int have = 0;
    for (JSONObject o : pilot.offices()) {
      if (!works(o)) continue;
      double one = 0;
      for (String to : sites(o)) one += pilot.takes(to) / 60_000.0;
      need += one * (o.has("inDay") ? o.optInt("inDay") : 2);
      have++;
    }
    // Sixteen hours count, in which somebody somewhere is awake; a fifth stays free for looks and comments.
    double can = 16 * 60 * 0.8 * Math.max(1, Math.min(wanted(), fits()));
    double each = have == 0 ? 2 * (pilot.takes("yt") + pilot.takes("fb") + pilot.takes("tt")) / 60_000.0 : need / have;
    return new JSONObject().put("percent", Math.round(need / can * 100)).put("hours", Math.round(need / 6) / 10.0).put("each", each / can * 100).put("have", have).put("post", Math.round((pilot.takes("yt") + pilot.takes("fb") + pilot.takes("tt")) / 180_000.0));
  }

  /** What the page of one office shows about its day. */
  JSONObject day(JSONObject o, long now) throws JSONException {
    ZoneId z = zone(o);
    int per = per(o, now);
    JSONArray at = new JSONArray();
    JSONArray pics = new JSONArray();
    for (long t : Day.starts(Day.of(now, z).plusDays(1), z, per, when(o), gap(), o.optString("id"))) at.put(t);
    for (long t : Day.starts(Day.of(now, z).plusDays(1), z, pics(o, now), when(o), gap(), o.optString("id") + "p")) pics.put(t);
    return new JSONObject().put("zone", z.getId()).put("per", per).put("pics", pics(o, now)).put("tomorrowPics", pics).put("warm", Day.day(o.optLong("since"), now, z)).put("full", o.optLong("since") > 0 ? Day.full(o.optLong("since"), z) : 0).put("tomorrow", at)
        .put("due", works(o) ? Day.due(now, z, per, when(o), gap(), o.optString("id"), did(o), false) : -1);
  }
}
