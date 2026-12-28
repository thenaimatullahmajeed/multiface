package com.naimat.multiface.save;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * Keeps the app at work while the autopilot is on, also with the screen off, and
 * while something is downloaded. It looks at the line again and again.
 */
public final class WorkService extends Service {
  private static boolean running;
  private static String shown = "";
  /** The phone reaches the internet. */
  static boolean online = true;
  private static boolean known;
  private static long lostAt;
  private final Handler main = new Handler(Looper.getMainLooper());
  private PowerManager.WakeLock awake;

  static boolean wanted(Context c) {
    Engine e = Engine.get(c);
    return e.store.setting("autopilot").equals("1") || e.busy() || !e.pilot.rounds.runs.isEmpty();
  }

  /** Comes up when there is something to do, and goes when there is not. */
  static void show(Context c) {
    boolean want = wanted(c);
    if (want == running) {
      if (running) fresh(c);
      return;
    }
    try {
      if (want) c.startForegroundService(new Intent(c, WorkService.class));
    } catch (IllegalStateException e) {
      // Android allows no new service right now; the next look tries again.
      android.util.Log.w("MultiFacePost", "service", e);
    }
  }

  private static void fresh(Context c) {
    String[] t = Engine.get(c).pilot.state();
    if ((t[0] + t[1]).equals(shown)) return;
    shown = t[0] + t[1];
    c.getSystemService(NotificationManager.class).notify(1, note(c, t));
  }

  private static Notification note(Context c, String[] t) {
    c.getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("work", "At work", NotificationManager.IMPORTANCE_LOW));
    return new Notification.Builder(c, "work")
        .setSmallIcon(R.drawable.ic_note)
        .setContentTitle(t[0])
        .setContentText(t[1])
        .setContentIntent(PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true)
        .setShowWhen(false)
        .build();
  }

  @Override
  public void onCreate() {
    super.onCreate();
    running = true;
    awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "multiface:work");
    awake.setReferenceCounted(false);
    getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(net, main);
  }

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    startForeground(1, note(this, Engine.get(this).pilot.state()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    main.removeCallbacks(beat);
    main.post(beat);
    return START_STICKY;
  }

  private final Runnable beat = this::beat;

  private void beat() {
    Engine e = Engine.get(this);
    e.pilot.tick();
    getSharedPreferences("auto", 0).edit().putLong("alive", System.currentTimeMillis()).apply();
    boolean busy = e.busy() || !e.pilot.rounds.runs.isEmpty();
    // The processor stays on only while something runs; between two posts an alarm wakes it.
    if (busy) awake.acquire(20 * 60_000L);
    else if (awake.isHeld()) awake.release();
    if (!wanted(this)) {
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelf();
      return;
    }
    fresh(this);
    AlarmManager a = getSystemService(AlarmManager.class);
    a.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 9 * 60_000, Start.alarm(this));
    main.postDelayed(beat, busy || Net.check ? 5000 : 20_000);
  }

  private final ConnectivityManager.NetworkCallback net =
      new ConnectivityManager.NetworkCallback() {
        @Override
        public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
          net(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) || Net.check);
        }

        @Override
        public void onLost(Network n) {
          net(false);
        }
      };

  private void net(boolean now) {
    if (known && now == online) return;
    known = true;
    online = now;
    long t = SystemClock.elapsedRealtime();
    Engine e = Engine.get(this);
    if (!now) lostAt = t;
    else if (lostAt > 0 && t - lostAt > 120_000 && Poster.me == null) e.pilot.note("No internet for " + (t - lostAt) / 60_000 + " minutes", "The posts waited, none was lost.");
    e.changed();
    if (now) e.pilot.tick();
  }

  @Override
  public void onDestroy() {
    running = false;
    shown = "";
    main.removeCallbacksAndMessages(null);
    if (awake.isHeld()) awake.release();
    getSystemService(ConnectivityManager.class).unregisterNetworkCallback(net);
    online = true;
    known = false;
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent i) {
    return null;
  }
}
