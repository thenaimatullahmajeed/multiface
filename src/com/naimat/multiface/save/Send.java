package com.naimat.multiface.save;

import android.net.Uri;

/** One video on its way: to a Page in a Facebook app ("fb"), or to a channel in a Studio ("yt"). */
record Send(int no, String post, String to, String app, String page, String title, String caption, boolean kids, Uri video) {
  boolean studio() {
    return to.equals("yt");
  }
}
