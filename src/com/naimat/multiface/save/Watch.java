package com.naimat.multiface.save;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/** Every quarter of an hour: is the helper still on? */
public final class Watch extends JobService {
  static void start(Context c) {
    JobScheduler s = c.getSystemService(JobScheduler.class);
    if (s.getPendingJob(9) != null) return;
    s.schedule(new JobInfo.Builder(9, new ComponentName(c, Watch.class)).setPeriodic(15 * 60_000L).build());
  }

  static boolean allowed(Context c) {
    String all = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    return all != null && all.contains(c.getPackageName() + "/") && Settings.Secure.getInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1;
  }

  /** The helper is gone although the autopilot is on: said at once, for nothing is posted without it. */
  static void look(Context c) {
    NotificationManager m = c.getSystemService(NotificationManager.class);
    if (Poster.me != null || !Engine.get(c).store.setting("autopilot").equals("1") || Engine.get(c).pilot.olds() == 0) {
      m.cancel("helper", 7);
      return;
    }
    m.createNotificationChannel(new NotificationChannel("team", "Posts", NotificationManager.IMPORTANCE_HIGH));
    String text = allowed(c) ? "Android stopped the helper. Turn MultiFace off and on once under Accessibility." : "The helper is off. Turn MultiFace on under Accessibility, then posting goes on.";
    m.notify("helper", 7,
        new Notification.Builder(c, "team").setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle("Nothing is being posted").setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text)).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build());
  }

  @Override
  public boolean onStartJob(JobParameters p) {
    look(this);
    return false;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    return false;
  }
}
