package com.naimat.multiface.save;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The team's answer in the notification, and what a Studio says about its upload. */
public final class Answer extends BroadcastReceiver {
  @Override
  public void onReceive(Context c, Intent i) {
    if (Poster.me == null || i.getAction() == null) return;
    if (i.getAction().equals(Poster.STUDIO)) {
      Poster.me.studio(i.getIntExtra("no", 0), String.valueOf(i.getStringExtra("state")), String.valueOf(i.getStringExtra("text")));
    } else Poster.me.answer_(i.getAction());
  }
}
