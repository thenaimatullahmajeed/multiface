package com.naimat.multiface.save;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Talks to the Studios without opening them: are you signed in, as whom, through which country? */
final class Studios {
  /** `signed` is 1, 0, or -1 while nobody knows. */
  record State(int signed, String who, String country, String version) {}

  private static final long EVERY = 15 * 60_000L;
  private final Context app;
  private final Runnable changed;
  private final Map<String, State> all = new HashMap<>();
  private final Map<String, Long> asked = new HashMap<>();
  private final Map<String, Integer> versions = new HashMap<>();
  private long read;
  private final ExecutorService work = Executors.newSingleThreadExecutor();
  private final Handler main = new Handler(Looper.getMainLooper());

  Studios(Context app, Runnable changed) {
    this.app = app;
    this.changed = changed;
  }

  static String base(String to) {
    return to.equals("tt") ? "com.naimat.tiktok" : "com.naimat.studio";
  }

  State of(String id) {
    return all.get(id);
  }

  /** Asks again when the last answer is old, or at once. The office's name goes along, for the Studio's own screen. */
  void ask(String id, String name, boolean now) {
    long t = System.currentTimeMillis();
    if (!id.startsWith("com.naimat.") || !now && t - asked.getOrDefault(id, 0L) < EVERY) return;
    asked.put(id, t);
    work.execute(
        () -> {
          State s = null;
          try {
            Bundle b = new Bundle();
            b.putString("name", name);
            Bundle r = app.getContentResolver().call(Uri.parse("content://" + id + ".talk"), "status", null, b);
            if (r != null) s = new State(r.getInt("signed", -1), r.getString("who", ""), r.getString("country", ""), r.getString("version", ""));
          } catch (RuntimeException e) {
            // An older Studio, or Android did not let it answer.
          }
          State got = s;
          main.post(
              () -> {
                State was = all.put(id, got);
                if (got != null && !got.equals(was)) changed.run();
              });
        });
  }

  /** The version of an app on this phone, 0 when it is not here. */
  int version(String id) {
    long t = System.currentTimeMillis();
    if (t - read > 60_000) {
      versions.clear();
      read = t;
    }
    return versions.computeIfAbsent(id, k -> {
      try {
        PackageInfo p = app.getPackageManager().getPackageInfo(k, 0);
        return Math.max(1, (int) p.getLongVersionCode());
      } catch (PackageManager.NameNotFoundException e) {
        return 0;
      }
    });
  }

  void forget() {
    read = 0;
    asked.clear();
  }
}
