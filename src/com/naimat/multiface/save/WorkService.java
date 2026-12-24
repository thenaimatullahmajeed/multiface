package com.naimat.multiface.save;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Keeps a download alive while the person looks at something else. */
public final class WorkService extends Service {
  private static boolean wanted;
  private static boolean running;
  private static int shown = -1;

  static void show(Context c, boolean busy) {
    if (busy == wanted) return;
    wanted = busy;
    shown = -1;
    try {
      if (busy) c.startForegroundService(new Intent(c, WorkService.class));
      // One that has not come up yet must not be stopped; it stops itself.
      else if (running) c.stopService(new Intent(c, WorkService.class));
    } catch (IllegalStateException e) {
      // Android allows no new service right now; the download still runs.
      wanted = false;
    }
  }

  static void progress(Context c, float p) {
    int percent = Math.round(p * 100);
    if (!running || !wanted || percent == shown) return;
    shown = percent;
    c.getSystemService(NotificationManager.class).notify(1, note(c, percent));
  }

  private static Notification note(Context c, int percent) {
    c.getSystemService(NotificationManager.class)
        .createNotificationChannel(
            new NotificationChannel("work", "Downloads", NotificationManager.IMPORTANCE_LOW));
    PendingIntent open =
        PendingIntent.getActivity(
            c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(c, "work")
        .setSmallIcon(R.drawable.ic_note)
        .setContentTitle(percent > 0 ? "Saving your post: " + percent + "%" : "Saving your post")
        .setProgress(100, percent, percent <= 0)
        .setContentIntent(open)
        .setOngoing(true)
        .build();
  }

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    running = true;
    if (Build.VERSION.SDK_INT >= 29) {
      startForeground(1, note(this, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    } else {
      startForeground(1, note(this, 0));
    }
    if (!wanted) stopSelf();
    return START_NOT_STICKY;
  }

  @Override
  public void onDestroy() {
    running = false;
  }

  @Override
  public IBinder onBind(Intent i) {
    return null;
  }
}
