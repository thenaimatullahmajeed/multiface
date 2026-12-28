package com.naimat.multiface.save;

import android.annotation.SuppressLint;
import android.app.Presentation;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.util.function.Consumer;

/**
 * Reads the offices' profiles on a screen of its own that nobody sees, also while
 * the phone's screen is off. One page at a time, never more.
 */
final class Reader implements Engine.Page {
  private final Context c;
  private final Engine engine;
  private final Handler main = new Handler(Looper.getMainLooper());
  private WebView page;
  private String tester = "";
  private ImageReader paper;
  private VirtualDisplay display;
  private Presentation stage;
  private final Runnable sleep = this::close;

  Reader(Context c, Engine engine) {
    this.c = c;
    this.engine = engine;
  }

  @SuppressLint("SetJavaScriptEnabled")
  private WebView page() {
    main.removeCallbacks(sleep);
    if (page != null) return page;
    page = new WebView(c);
    Testers.dress(page, tester);
    WebSettings s = page.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setMediaPlaybackRequiresUserGesture(true);
    s.setBlockNetworkImage(true);
    engine.agent = s.getUserAgentString();
    Testers.cookies(tester).setAcceptThirdPartyCookies(page, true);
    page.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            String scheme = String.valueOf(r.getUrl().getScheme());
            return !(scheme.equals("https") || Net.check && scheme.equals("http"));
          }

          @Override
          public void onPageFinished(WebView v, String url) {
            Testers.cookies(tester).flush();
            engine.pageLoaded(Reader.this);
          }

          @Override
          public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
            // Android took its memory: the next read makes a new page.
            close();
            return true;
          }
        });
    DisplayMetrics d = c.getResources().getDisplayMetrics();
    int wide = Math.min(d.widthPixels, d.heightPixels), high = Math.max(d.widthPixels, d.heightPixels);
    paper = ImageReader.newInstance(wide, high, ImageFormat.PRIVATE, 3, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);
    paper.setOnImageAvailableListener(
        r -> {
          try (Image i = r.acquireLatestImage()) {
            // Looked at by nobody; only so that the page can draw the next one.
          } catch (IllegalStateException | UnsupportedOperationException e) {
            // Closed meanwhile.
          }
        },
        main);
    display = c.getSystemService(DisplayManager.class).createVirtualDisplay("reader", wide, high, d.densityDpi, paper.getSurface(), 0);
    stage = new Presentation(c, display.getDisplay());
    stage.setContentView(page);
    stage.show();
    return page;
  }

  /** Another testing account has another profile, so it gets a page of its own. */
  @Override
  public void as(String who) {
    if (who.equals(tester)) return;
    close();
    tester = who;
  }

  @Override
  public void open(String url) {
    page().loadUrl(url);
  }

  @Override
  public void ask(String script, Consumer<String> answer) {
    if (page == null) answer.accept(null);
    else page.evaluateJavascript(script, answer::accept);
  }

  @Override
  public void rest() {
    main.removeCallbacks(sleep);
    main.postDelayed(sleep, 45_000);
  }

  /** The memory goes back to the phone as soon as nothing is read. */
  void close() {
    main.removeCallbacks(sleep);
    if (page == null) return;
    WebView p = page;
    page = null;
    stage.dismiss();
    p.destroy();
    display.release();
    paper.close();
  }
}
