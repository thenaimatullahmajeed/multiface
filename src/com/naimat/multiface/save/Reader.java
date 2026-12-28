package com.naimat.multiface.save;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.util.function.Consumer;

/**
 * Reads the offices' profiles behind everything else. Its page stands beside the
 * screen, where nobody sees or touches it, so a post in front and a new video
 * behind it go on at the same time. One page at a time, never more.
 */
final class Reader implements Engine.Page {
  private final Context c;
  private final Engine engine;
  private final Handler main = new Handler(Looper.getMainLooper());
  private WebView page;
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
    WebSettings s = page.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setMediaPlaybackRequiresUserGesture(true);
    s.setBlockNetworkImage(true);
    engine.agent = s.getUserAgentString();
    CookieManager.getInstance().setAcceptThirdPartyCookies(page, true);
    page.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            String scheme = String.valueOf(r.getUrl().getScheme());
            return !(scheme.equals("https") || Net.check && scheme.equals("http"));
          }

          @Override
          public void onPageFinished(WebView v, String url) {
            CookieManager.getInstance().flush();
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
    WindowManager.LayoutParams p =
        new WindowManager.LayoutParams(d.widthPixels, d.heightPixels, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT);
    p.gravity = Gravity.TOP | Gravity.START;
    // One column of it stays on the screen, nearly clear, or Android would let the page sleep.
    p.x = 1 - d.widthPixels;
    p.alpha = 0.01f;
    c.getSystemService(WindowManager.class).addView(page, p);
    return page;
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
    c.getSystemService(WindowManager.class).removeView(p);
    p.destroy();
  }
}
