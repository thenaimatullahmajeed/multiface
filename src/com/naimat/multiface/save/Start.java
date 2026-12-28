package com.naimat.multiface.save;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The phone was switched on, the app was updated, or its alarm went off: the work goes on by itself. */
public final class Start extends BroadcastReceiver {
  static PendingIntent alarm(Context c) {
    return PendingIntent.getBroadcast(c, 9, new Intent(c, Start.class).setAction("look"), PendingIntent.FLAG_IMMUTABLE);
  }

  @Override
  public void onReceive(Context c, Intent i) {
    Engine e = Engine.get(c);
    String what = String.valueOf(i.getAction());
    if (what.equals(Intent.ACTION_BOOT_COMPLETED) || what.equals("android.intent.action.QUICKBOOT_POWERON")) {
      if (e.store.setting("boot").equals("0")) return;
      e.pilot.woke();
    }
    WorkService.show(c);
    e.pilot.tick();
  }
}
