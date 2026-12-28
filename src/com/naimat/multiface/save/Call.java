package com.naimat.multiface.save;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/** Calls a person: one notice for each thing that needs a hand, never the same one twice. */
final class Call {
  private Call() {}

  static void tell(Context c, String tag, String title, String text) {
    NotificationManager m = c.getSystemService(NotificationManager.class);
    m.createNotificationChannel(new NotificationChannel("team", "Posts", NotificationManager.IMPORTANCE_HIGH));
    m.notify(
        tag, 7,
        new Notification.Builder(c, "team")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(c, 4, new Intent(c, MainActivity.class).putExtra("open", "needs"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build());
  }

  static void untell(Context c, String tag) {
    c.getSystemService(NotificationManager.class).cancel(tag, 7);
  }
}
