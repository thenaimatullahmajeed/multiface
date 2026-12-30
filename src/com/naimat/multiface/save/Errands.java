package com.naimat.multiface.save;

import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Small ways into the room of an office beside the posts: one at a time, never
 * while the office posts or a person is in it. What a member waits for goes first.
 */
final class Errands {
  static final class Errand {
    final int no;
    final String office;
    final String to;
    final String kind;
    final JSONObject data;
    final boolean hurry;
    final Consumer<JSONObject> then;
    /** Told for each part of a longer errand. */
    Consumer<JSONObject> one;
    long most = 6 * 60_000L;
    long since;

    Errand(int no, String office, String to, String kind, JSONObject data, boolean hurry, Consumer<JSONObject> then) {
      this.no = no;
      this.office = office;
      this.to = to;
      this.kind = kind;
      this.data = data;
      this.hurry = hurry;
      this.then = then;
    }
  }

  private final Pilot pilot;
  private final List<Errand> line = new ArrayList<>();
  Errand now;
  private int count;

  Errands(Pilot pilot) {
    this.pilot = pilot;
  }

  Errand add(String office, String to, String kind, JSONObject data, boolean hurry, Consumer<JSONObject> then, String... pages) {
    JSONArray all = new JSONArray();
    for (String p : pages) all.put(p);
    try {
      data.put("pages", all);
    } catch (JSONException e) {
      return null;
    }
    // Numbers of their own, far from those of the posts.
    Errand e = new Errand(1_000_000_000 + ++count, office, to, kind, data, hurry, then);
    int at = 0;
    while (hurry && at < line.size() && line.get(at).hurry) at++;
    line.add(hurry ? at : line.size(), e);
    return e;
  }

  boolean has(String office, String to, String kind) {
    if (now != null && now.office.equals(office) && now.to.equals(to) && now.kind.equals(kind)) return true;
    for (Errand e : line) if (e.office.equals(office) && e.to.equals(to) && e.kind.equals(kind)) return true;
    return false;
  }

  int waiting() {
    return line.size() + (now == null ? 0 : 1);
  }

  boolean idle() {
    return waiting() == 0;
  }

  /** This office is in use by an errand. */
  boolean in(String group) {
    JSONObject o = now == null ? null : pilot.office(now.office);
    return o != null && Rounds.group(o).equals(group);
  }

  void step(long time) {
    if (now != null) {
      long most = now.kind.equals("file") ? 20 * 60_000L : now.most;
      if (time - now.since > most) heard(now.no, "{\"state\":\"failed\",\"text\":\"No answer\"}");
      return;
    }
    if (line.isEmpty() || !pilot.online()) return;
    boolean tight = !pilot.rounds.runs.isEmpty() && pilot.rounds.brake().matches("ram|hot");
    for (int i = 0; i < line.size(); i++) {
      Errand e = line.get(i);
      JSONObject o = pilot.office(e.office);
      if (o == null || pilot.rounds.room(o) == null) {
        line.remove(i--);
        e.then.accept(new JSONObject());
        continue;
      }
      if (pilot.rounds.busy(o) || tight && !e.hurry) continue;
      line.remove(i);
      now = e;
      e.since = time;
      Bundle b = new Bundle();
      b.putInt("no", e.no);
      b.putString("office", e.office);
      b.putString("to", e.to);
      b.putString("kind", e.kind);
      b.putString("text", e.data.toString());
      pilot.rounds.write();
      pilot.rounds.ask(Web.VISIT, b);
      pilot.changed();
      return;
    }
  }

  void one(int no, String text) {
    if (now == null || now.no != no || now.one == null) return;
    try {
      now.one.accept(new JSONObject(text));
    } catch (JSONException e) {
      android.util.Log.w("MultiFacePost", "one", e);
    }
    pilot.changed();
  }

  void heard(int no, String text) {
    Errand e = now;
    if (e == null || e.no != no) return;
    now = null;
    JSONObject r;
    try {
      r = new JSONObject(text);
    } catch (JSONException x) {
      r = new JSONObject();
    }
    String state = r.optString("state");
    if (!state.equals("ok")) android.util.Log.i("MultiFacePost", "errand " + e.office + " " + e.to + " " + e.kind + " " + state + ": " + r.optString("text"));
    if (state.matches("login|check") && !e.to.equals("drive") && !e.kind.equals("twin")) pilot.stopped(e.office, e.to, state, r.optString("text"));
    e.then.accept(r);
    pilot.changed();
    new android.os.Handler(android.os.Looper.getMainLooper()).post(pilot::tick);
  }

  /** The engine is gone: what ran is told so, the rest waits for the next one. */
  void lost() {
    if (now != null) heard(now.no, "{\"state\":\"" + (now.kind.equals("reply") ? "look" : "net") + "\",\"text\":\"The page closed\"}");
  }
}
