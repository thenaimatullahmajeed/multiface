package com.naimat.multiface.save;

import android.net.Uri;

/** One video on its way: to a Page in a Facebook app ("fb"), or to a channel or profile in a Studio ("yt", "tt"). */
record Send(int no, String post, String to, String app, String page, String title, String caption, boolean kids, Uri video, boolean test) {
  boolean studio() {
    return !to.equals("fb");
  }
}
