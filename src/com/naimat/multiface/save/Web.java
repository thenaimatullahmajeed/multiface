package com.naimat.multiface.save;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * The engine's side of the app. It does what the main part asks and gives its
 * memory back as soon as nothing runs and nobody looks at a page.
 */
public final class Web extends Service {
  static final int POST = 1, STOP = 2, LOOK = 3, COOKIES = 4, PUT = 5, WIPE = 6, HELLO = 7, VISIT = 8, PEEK = 9;
  private static final long IDLE = 2 * 60_000;
  static Web me;
  /** The office that a person has open, "" when none. */
  static String person = "";
  private static Messenger ear;
  private static final Handler main = new Handler(Looper.getMainLooper());
  private final List<Worker> workers = new ArrayList<>();
  private final List<Visit> visits = new ArrayList<>();
  private Rooms rooms;

  @Override
  public void onCreate() {
    super.onCreate();
    me = this;
    rooms = Rooms.get(this);
    rest();
  }

  private final Messenger door = new Messenger(new Handler(Looper.getMainLooper(), this::asked));

  @Override
  public IBinder onBind(Intent i) {
    return door.getBinder();
  }

  private boolean asked(Message m) {
    Bundle b = m.getData();
    if (m.replyTo != null) ear = m.replyTo;
    String office = b.getString("office", "");
    switch (m.what) {
      case POST -> {
        main.removeCallbacks(bye);
        rooms.ready(() -> {
          Worker w = new Worker(rooms, b, this::heard);
          workers.add(w);
          w.start();
        });
      }
      case STOP -> {
        for (Worker w : new ArrayList<>(workers)) if (w.no == b.getInt("no")) w.stop();
      }
      case VISIT -> {
        main.removeCallbacks(bye);
        rooms.ready(() -> {
          try {
            Visit v = new Visit(rooms, b, ears);
            visits.add(v);
            v.start();
          } catch (org.json.JSONException e) {
            Log.w("Office", "visit", e);
          }
        });
      }
      case LOOK -> {
        rest();
        rooms.ready(() -> signed());
      }
      case COOKIES -> {
        rest();
        rooms.ready(() -> rooms.ask("cookies", x -> tell("cookies", office, "text", x == null ? "" : String.valueOf(x)), Rooms.jar(office)));
      }
      case PUT -> {
        rest();
        rooms.ready(() -> rooms.ask("put", x -> signed(), Rooms.jar(office), b.getString("text")));
      }
      case PEEK -> {
        // One small picture of every page at work; nothing is drawn when nobody asks.
        for (Stage s : new ArrayList<>(Stage.all)) s.shoot(this, () -> tell("peeked", s.office));
      }
      case WIPE -> {
        rest();
        getSharedPreferences("web", 0).edit().remove("channel" + office).apply();
        rooms.ready(() -> {
          rooms.runtime.getStorageController().clearDataForSessionContext(office);
          main.postDelayed(Web::signed, 1500);
        });
      }
      default -> tell("person", person);
    }
    return true;
  }

  private void heard(Worker w, String state, String text) {
    Log.i("Office", w.no + " " + w.office + " " + w.to + " " + state + ": " + text);
    if (!state.matches("step|publish|link|note")) workers.remove(w);
    Bundle b = new Bundle();
    b.putInt("no", w.no);
    b.putString("state", state);
    b.putString("text", text);
    send("state", w.office, b);
    if (state.equals("shared")) signed();
    rest();
  }

  private final Visit.Ear ears =
      new Visit.Ear() {
        @Override
        public void at(Visit v, JSONObject answer) {
          back(v, answer);
        }

        @Override
        public void one(Visit v, JSONObject answer) {
          Bundle b = new Bundle();
          b.putInt("no", v.no);
          b.putString("text", answer.toString());
          send("one", v.office, b);
        }
      };

  private void back(Visit v, JSONObject answer) {
    visits.remove(v);
    Bundle b = new Bundle();
    b.putInt("no", v.no);
    b.putString("text", answer.toString());
    send("errand", v.office, b);
    rest();
  }

  /** Tells the main part, for every room, on which sites it is signed in. */
  static void signed() {
    if (me == null) return;
    Rooms r = me.rooms;
    for (String id : new ArrayList<>(r.rooms.keySet())) {
      r.ask("signed", x -> {
        if (x instanceof JSONObject o) tell("signed", id, "text", o.toString());
      }, Rooms.jar(id));
    }
  }

  /** The person went out of the office; its sign-ins may be new. */
  static void left() {
    person = "";
    signed();
    main.postDelayed(() -> { if (person.isEmpty()) tell("person", ""); }, 700);
  }

  static void tell(String what, String office, String... more) {
    Bundle b = new Bundle();
    for (int i = 0; i + 1 < more.length; i += 2) b.putString(more[i], more[i + 1]);
    send(what, office, b);
  }

  private static void send(String what, String office, Bundle b) {
    if (ear == null) return;
    b.putString("what", what);
    b.putString("office", office);
    Message m = Message.obtain();
    m.setData(b);
    try {
      ear.send(m);
    } catch (RemoteException e) {
      ear = null;
    }
  }

  // ------------------------------------------------------------ the memory

  static void rest() {
    main.removeCallbacks(bye);
    main.postDelayed(bye, IDLE);
  }

  static void stay() {
    main.removeCallbacks(bye);
  }

  private static final Runnable bye =
      () -> {
        if (!person.isEmpty() || Browse.alive || Live.me != null || me != null && !(me.workers.isEmpty() && me.visits.isEmpty())) return;
        tell("bye", "");
      };

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    if (rooms.debug && i != null) Probe.run(rooms, i);
    return START_NOT_STICKY;
  }

  @Override
  public boolean onUnbind(Intent i) {
    ear = null;
    return false;
  }

  @Override
  public void onDestroy() {
    me = null;
    super.onDestroy();
    // The engine stays in the memory as long as its process does.
    if (!Browse.alive) main.postDelayed(() -> { if (!Browse.alive && me == null) android.os.Process.killProcess(android.os.Process.myPid()); }, 500);
  }
}
