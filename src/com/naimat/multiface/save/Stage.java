package com.naimat.multiface.save;

import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import java.util.ArrayList;
import java.util.List;
import org.mozilla.geckoview.GeckoDisplay;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;

/**
 * A screen that nobody sees: a page works on it while the phone's own screen is off or shows
 * something else. A member may look in at any time; then the very same page moves to the glass
 * and back again, without loading anew.
 */
final class Stage {
  /** Who works on it. */
  interface Owner {
    /** A person takes over: nothing is pressed by the app any more. */
    void take();

    /** The person is through. */
    void done();

    void stop();
  }

  static final int WIDE = 1080;
  static final int HIGH = 1920;
  /** All that are open, the newest last. */
  static final List<Stage> all = new ArrayList<>();
  private static Handler side;
  final String office;
  final String to;
  /** True for the posts, false for a short look into a list. */
  final boolean post;
  final Owner owner;
  String text = "";
  boolean taken;
  private final GeckoSession session;
  private ImageReader paper;
  private GeckoDisplay display;
  private GeckoView glass;

  Stage(GeckoSession s, String office, String to, boolean post, String text, Owner owner) {
    session = s;
    this.office = office;
    this.to = to;
    this.post = post;
    this.text = text;
    this.owner = owner;
    hidden();
    all.add(this);
    if (Live.me != null) Live.me.look();
  }

  private void hidden() {
    paper = ImageReader.newInstance(WIDE, HIGH, ImageFormat.PRIVATE, 3, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);
    paper.setOnImageAvailableListener(
        r -> {
          try (Image i = r.acquireLatestImage()) {
            // Looked at by nobody; only so that the page can draw the next one.
          } catch (IllegalStateException | UnsupportedOperationException e) {
            // Closed meanwhile.
          }
        },
        side());
    display = session.acquireDisplay();
    display.surfaceChanged(new GeckoDisplay.SurfaceInfo.Builder(paper.getSurface()).size(WIDE, HIGH).build());
  }

  private void unhidden() {
    if (display == null) return;
    display.surfaceDestroyed();
    session.releaseDisplay(display);
    paper.close();
    display = null;
  }

  int wide() {
    return glass == null || glass.getWidth() == 0 ? WIDE : glass.getWidth();
  }

  int high() {
    return glass == null || glass.getHeight() == 0 ? HIGH : glass.getHeight();
  }

  /** The page moves to the glass. */
  void show(GeckoView view) {
    if (glass == view) return;
    if (glass != null) glass.releaseSession();
    unhidden();
    if (view.getSession() != null) view.releaseSession();
    glass = view;
    view.setSession(session);
    awake();
  }

  /** And back to where nobody sees it; it goes on all the time. */
  void hide() {
    if (glass == null) return;
    glass.releaseSession();
    glass = null;
    hidden();
    awake();
  }

  private boolean shooting;

  /** The last small picture of an office at work, written for the page with all of them. */
  static java.io.File shot(android.content.Context c, String office) {
    return new java.io.File(c.getCacheDir(), "live-" + office.replaceAll("\\W", "") + ".jpg");
  }

  void shoot(android.content.Context c, Runnable then) {
    if (shooting) return;
    org.mozilla.geckoview.GeckoResult<android.graphics.Bitmap> r;
    try {
      r = display != null ? display.screenshot().aspectPreservingSize(360).capture() : glass != null ? glass.capturePixels() : null;
    } catch (RuntimeException e) {
      // Nothing was drawn on it yet.
      return;
    }
    if (r == null) return;
    shooting = true;
    r.accept(b -> {
      if (b != null) side().post(() -> {
        java.io.File to = shot(c, office), part = new java.io.File(to.getPath() + ".part");
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(part)) {
          android.graphics.Bitmap small = b.getWidth() > 420 ? android.graphics.Bitmap.createScaledBitmap(b, 360, 360 * b.getHeight() / b.getWidth(), true) : b;
          small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, o);
        } catch (java.io.IOException e) {
          return;
        } finally {
          new Handler(android.os.Looper.getMainLooper()).post(() -> shooting = false);
        }
        if (part.renameTo(to)) new Handler(android.os.Looper.getMainLooper()).post(then);
      });
      else shooting = false;
    }, e -> shooting = false);
  }

  private static Handler side() {
    if (side == null) {
      HandlerThread t = new HandlerThread("stage");
      t.start();
      side = new Handler(t.getLooper());
    }
    return side;
  }

  private void awake() {
    session.setActive(true);
    session.setFocused(true);
  }

  void say(String text) {
    this.text = text;
    if (Live.me != null) Live.me.look();
  }

  void close() {
    all.remove(this);
    if (glass != null) glass.releaseSession();
    glass = null;
    unhidden();
    if (Live.me != null) Live.me.gone(this);
  }

  /** What an office is at, a post before a look into a list. */
  static Stage of(String office) {
    Stage best = null;
    for (Stage s : all) if (s.office.equals(office) && (best == null || s.post || !best.post)) best = s;
    return best;
  }
}
