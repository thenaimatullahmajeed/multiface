package com.naimat.multiface.save;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * An empty window that Facebook is opened in. The window is the app's own, so it
 * can be taken away after the post with all that stands in it, which is the same
 * as swiping Facebook away, without a finger and without a wait.
 */
public final class Door extends Activity {
  private static Intent next;

  static void open(Context c, Intent i) {
    next = i;
    c.startActivity(new Intent(c, Door.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
  }

  static void shut(Context c) {
    for (ActivityManager.AppTask t : c.getSystemService(ActivityManager.class).getAppTasks()) {
      try {
        ComponentName n = t.getTaskInfo().baseIntent.getComponent();
        if (n != null && n.getClassName().equals(Door.class.getName())) t.finishAndRemoveTask();
      } catch (RuntimeException e) {
        // It went away by itself.
      }
    }
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    Intent i = next;
    next = null;
    if (i == null) {
      finish();
      return;
    }
    try {
      startActivityForResult(i, 1);
    } catch (RuntimeException e) {
      Log.w("MultiFacePost", "door", e);
      finish();
    }
  }

  /** Facebook is through, or went to a window of its own; what still stands in this one stays. */
  @Override
  protected void onActivityResult(int code, int result, Intent data) {
    finish();
  }
}
