package com.naimat.multiface.auto;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The team's answer in the notification. */
public final class Answer extends BroadcastReceiver {
  @Override
  public void onReceive(Context c, Intent i) {
    if (Poster.me != null && i.getAction() != null) Poster.me.answer_(i.getAction());
  }
}
