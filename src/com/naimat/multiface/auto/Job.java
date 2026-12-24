package com.naimat.multiface.auto;

import android.net.Uri;

/** One video for one Page. */
record Job(String app, String page, String caption, Uri video) {}
