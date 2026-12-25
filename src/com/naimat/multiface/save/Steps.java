package com.naimat.multiface.save;

import java.util.List;
import java.util.Locale;

/**
 * Decides the next touch from what is on Facebook's screen. It looks for names,
 * never for places, and knows only the way that the team recorded:
 * New post, Add text, Reel Settings, Share now.
 */
final class Steps {
  /** Something on the screen, as Android describes it. */
  record Item(String text, String desc, String hint, boolean enabled, boolean edit, boolean checked, int top, int bottom) {
    boolean is(String... names) {
      for (String n : names) if (same(text, n) || same(desc, n) || same(hint, n)) return true;
      return false;
    }

    boolean starts(String n) {
      return low(text).startsWith(low(n)) || low(desc).startsWith(low(n)) || low(hint).startsWith(low(n));
    }
  }

  enum Do { WAIT, PRESS, TYPE, SHARE, DONE, WRONG_PAGE, BOOST_ON, SIGNED_OUT }

  /** What to do, to which item, and the words for the screen and the report. */
  record Move(Do what, int item, String say) {}

  private static final String ASK = "What's on your mind?";
  private static final String DESCRIBE = "Describe your reel";

  private final String page;
  private final String caption;
  boolean pageSeen;
  boolean shared;
  /** The page with Share now was reached. */
  boolean lastPage;
  private int pageMisses;

  Steps(String page, String caption) {
    this.page = page;
    this.caption = caption;
  }

  static String low(String s) {
    return s.replace('\u2019', '\'').replace('\u00a0', ' ').replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
  }

  static boolean same(String a, String b) {
    return !a.isEmpty() && low(a).equals(low(b));
  }

  private static int find(List<Item> all, String... names) {
    for (int i = 0; i < all.size(); i++) if (all.get(i).is(names)) return i;
    return -1;
  }

  private static int edit(List<Item> all) {
    for (int i = 0; i < all.size(); i++) if (all.get(i).edit) return i;
    return -1;
  }

  /** Facebook may colour hashtags or cut a long caption, so its beginning counts. */
  private boolean captionIn(List<Item> all) {
    String want = low(caption);
    want = want.substring(0, Math.min(40, want.length()));
    for (Item i : all) if (low(i.text).startsWith(want) || low(i.desc).startsWith(want)) return true;
    return false;
  }

  /** Facebook asks who this is; pressing on would only make it worse. */
  private static boolean signedOut(List<Item> all) {
    if (find(all, "Forgot password?", "Forgotten password?", "Create new account", "Log into another account") >= 0) return true;
    for (Item i : all) {
      String t = low(i.text.isEmpty() ? i.desc : i.text);
      if (t.length() < 160 && t.matches("(?:.* )?(?:confirm (?:it's you|your identity|you're human)|your account (?:has been |is |was )?(?:locked|suspended|disabled|restricted)|we (?:suspended|locked|disabled) your account|session expired|please log in again).*")) return true;
    }
    return false;
  }

  Move next(List<Item> all) {
    if (shared) return after(all);
    if (lastPage(all)) {
      lastPage = true;
      return settings(all);
    }
    if (find(all, "Add text") >= 0 && edit(all) >= 0) return text(all);
    if (find(all, "New post", "Create post") >= 0) return compose(all);
    // Asked last: a caption may well speak of such things.
    if (signedOut(all)) return new Move(Do.SIGNED_OUT, -1, "Facebook asks to sign in or to confirm the account");
    return new Move(Do.WAIT, -1, "");
  }

  static boolean lastPage(List<Item> all) {
    return find(all, "Reel Settings", "Post settings", "Share now") >= 0;
  }

  private Move compose(List<Item> all) {
    if (!pageSeen) {
      if (find(all, page) < 0) {
        // The name may come a moment after the screen itself.
        if (++pageMisses > 12) return new Move(Do.WRONG_PAGE, -1, "This app is not on the Page " + page);
        return new Move(Do.WAIT, -1, "Checking the Page name");
      }
      pageSeen = true;
    }
    if (!captionIn(all)) {
      int e = edit(all);
      if (e >= 0) return new Move(Do.TYPE, e, "Writing the caption");
      for (int i = 0; i < all.size(); i++) {
        if (all.get(i).starts(ASK)) return new Move(Do.PRESS, i, "Opening the caption");
      }
      return new Move(Do.WAIT, -1, "Looking for the caption");
    }
    int n = find(all, "Next");
    if (n >= 0 && all.get(n).enabled) return new Move(Do.PRESS, n, "Next");
    return new Move(Do.WAIT, -1, "Waiting for Next");
  }

  private Move text(List<Item> all) {
    if (!captionIn(all)) return new Move(Do.TYPE, edit(all), "Writing the caption");
    int d = find(all, "Done");
    return d >= 0 ? new Move(Do.PRESS, d, "Caption is in") : new Move(Do.WAIT, -1, "Waiting for Done");
  }

  private Move settings(List<Item> all) {
    // Without the Page name on the way here, nothing is posted.
    if (!pageSeen) return new Move(Do.WRONG_PAGE, -1, "The Page name was never seen");
    int b = find(all, "Boost post", "Boost reel");
    if (b >= 0) {
      Item row = all.get(b);
      for (Item i : all) {
        if (i.checked && i.bottom > row.top && i.top < row.bottom) return new Move(Do.BOOST_ON, -1, "Boost is on, that costs money");
      }
    }
    if (!captionIn(all)) {
      for (int i = 0; i < all.size(); i++) {
        if (all.get(i).edit && (all.get(i).starts(DESCRIBE) || all.get(i).text.isEmpty())) return new Move(Do.TYPE, i, "Writing the caption");
      }
      return new Move(Do.WAIT, -1, "Looking for the caption");
    }
    int s = find(all, "Share now");
    if (s >= 0 && all.get(s).enabled) return new Move(Do.SHARE, s, "Share now");
    return new Move(Do.WAIT, -1, "Waiting for Share now");
  }

  /** After Share now nothing is ever pressed again. */
  private Move after(List<Item> all) {
    boolean still = find(all, "Share now", "Reel Settings") >= 0;
    return still ? new Move(Do.WAIT, -1, "Facebook is taking it") : new Move(Do.DONE, -1, "Shared");
  }
}
