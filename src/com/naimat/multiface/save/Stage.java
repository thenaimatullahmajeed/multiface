package com.naimat.multiface.save;

import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import org.mozilla.geckoview.GeckoDisplay;
import org.mozilla.geckoview.GeckoSession;

/** A screen that nobody sees: a page works on it while the phone's own screen is off or shows something else. */
final class Stage {
  static final int WIDE = 1080;
  static final int HIGH = 1920;
  private static Handler side;
  private final ImageReader paper;
  final GeckoDisplay display;
  private final GeckoSession session;

  Stage(GeckoSession s) {
    if (side == null) {
      HandlerThread t = new HandlerThread("stage");
      t.start();
      side = new Handler(t.getLooper());
    }
    session = s;
    paper = ImageReader.newInstance(WIDE, HIGH, ImageFormat.PRIVATE, 3, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);
    paper.setOnImageAvailableListener(
        r -> {
          try (Image i = r.acquireLatestImage()) {
            // Looked at by nobody; only so that the page can draw the next one.
          } catch (IllegalStateException | UnsupportedOperationException e) {
            // Closed meanwhile.
          }
        },
        side);
    display = s.acquireDisplay();
    display.surfaceChanged(new GeckoDisplay.SurfaceInfo.Builder(paper.getSurface()).size(WIDE, HIGH).build());
  }

  void close() {
    display.surfaceDestroyed();
    session.releaseDisplay(display);
    paper.close();
  }
}
