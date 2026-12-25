package com.naimat.multiface.save;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** What a Studio says about its upload. */
public final class Answer extends BroadcastReceiver {
  @Override
  public void onReceive(Context c, Intent i) {
    if (Poster.me == null || !Poster.STUDIO.equals(i.getAction())) return;
    Poster.me.studio(i.getIntExtra("no", 0), String.valueOf(i.getStringExtra("state")), String.valueOf(i.getStringExtra("text")));
  }
}
