package com.naimat.tiktok;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONException;

/**
 * TikTok Studio for one office. The page is TikTok's own, and so is the
 * sign-in; this app only keeps it apart from the other offices. It has no
 * browser inside: the phone's own WebView shows the page.
 */
public final class MainActivity extends Activity {
  private static final String SITE = "https://www.tiktok.com";
  private static final String[] NAMES = {"Stats", "Posts", "Upload", "Comments"};
  private static final String[] PATHS = {"/tiktokstudio/analytics", "/tiktokstudio/content", "/tiktokstudio/upload", "/tiktokstudio/comment"};
  /** The width that Studio is made for. */
  private static final int WIDE = 1080;
  private static final int PICK = 7;
  private static final int BLUE = Color.parseColor("#7FB2FF");
  /** Left alone in the background for this long, the app gives its memory back. */
  private static final long REST = 3 * 60_000;

  private SharedPreferences saved;
  private String site = SITE;
  private boolean debug;
  private FrameLayout middle;
  private WebView web;
  /** A window that TikTok opened for a sign-in. */
  private WebView popup;
  private ProgressBar line;
  private TextView note;
  private final TextView[] tabs = new TextView[4];
  private String script = "";
  private String url = "";
  /** A shared video that waits for the page to ask for a file. */
  private Uri video;
  private long since;
  private long pressed;
  /** A video was given to this page, which may be uploading it. */
  private boolean uploading;
  private ValueCallback<Uri[]> answer;
  private final Handler main = new Handler(Looper.getMainLooper());

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    saved = getSharedPreferences("studio", MODE_PRIVATE);
    debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    if (debug && getIntent().hasExtra("check")) site = getIntent().getStringExtra("check");
    try (InputStream in = getAssets().open("page.js")) {
      java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
      byte[] part = new byte[8192];
      for (int n; (n = in.read(part)) > 0; ) b.write(part, 0, n);
      script = b.toString("UTF-8");
    } catch (IOException e) {
      Log.w("Studio", "page.js", e);
    }
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(getColor(R.color.ground));
    root.setFitsSystemWindows(true);
    line = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    root.addView(line, new LinearLayout.LayoutParams(-1, dp(3)));
    note = text("", 14);
    note.setPadding(dp(16), dp(12), dp(16), dp(12));
    note.setBackgroundColor(BLUE);
    note.setTextColor(Color.parseColor("#14162A"));
    note.setVisibility(View.GONE);
    note.setOnClickListener(v -> say(""));
    root.addView(note);
    middle = new FrameLayout(this);
    root.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
    root.addView(bar(), new LinearLayout.LayoutParams(-1, dp(60)));
    setContentView(root);
    fresh();
    if (!take(getIntent())) web.loadUrl(site + "/tiktokstudio");
  }

  /** A new page, at the start or after Android took the old one's memory. */
  private void fresh() {
    if (web != null) {
      middle.removeView(web);
      web.destroy();
    }
    web = page();
    middle.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
  }

  @SuppressWarnings("SetJavaScriptEnabled")
  private WebView page() {
    WebView w = new WebView(this);
    // Pages count on white paper where they paint nothing themselves.
    w.setBackgroundColor(Color.WHITE);
    WebSettings s = w.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setUseWideViewPort(true);
    s.setLoadWithOverviewMode(true);
    s.setBuiltInZoomControls(true);
    s.setDisplayZoomControls(false);
    s.setTextZoom(100);
    s.setSupportMultipleWindows(true);
    s.setJavaScriptCanOpenWindowsAutomatically(true);
    s.setAllowFileAccess(false);
    // Nothing plays by itself: that costs most of the work.
    s.setMediaPlaybackRequiresUserGesture(true);
    s.setUserAgentString(desktop(s.getUserAgentString()));
    CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
    if (debug) WebView.setWebContentsDebuggingEnabled(true);
    w.setWebViewClient(new Page());
    w.setWebChromeClient(new Window());
    return w;
  }

  /** What "Desktop site" says in the phone's own browser; Studio has no phone page. */
  private static String desktop(String phone) {
    Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(phone);
    return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + (m.find() ? m.group(1) : "130") + ".0.0.0 Safari/537.36";
  }

  // ------------------------------------------------------------- the memory

  private final Runnable leave =
      () -> {
        CookieManager.getInstance().flush();
        finishAndRemoveTask();
      };

  @Override
  protected void onStart() {
    super.onStart();
    main.removeCallbacks(leave);
    if (web != null) web.onResume();
  }

  @Override
  protected void onStop() {
    CookieManager.getInstance().flush();
    // While a video goes up the page stays awake; else it sleeps, and is gone soon.
    if (!uploading && video == null && answer == null && web != null) {
      web.onPause();
      main.postDelayed(leave, debug ? 5000 : REST);
    }
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    main.removeCallbacksAndMessages(null);
    shut();
    if (web != null) {
      middle.removeView(web);
      web.destroy();
      web = null;
    }
    super.onDestroy();
    // The engine stays in memory as long as the process does.
    if (isFinishing()) main.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 1200);
  }

  // ------------------------------------------------------- a shared video

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    setIntent(i);
    if (!uploading || !Intent.ACTION_SEND.equals(i.getAction())) take(i);
    else new AlertDialog.Builder(this)
        .setMessage("A video is in this page already. Start a new one? What is not posted yet is lost.")
        .setNegativeButton("Keep it", null)
        .setPositiveButton("New video", (d, w) -> take(i))
        .show();
  }

  /** A video from MultiFace or the Gallery. The page reads it where it lies, without a copy. */
  private boolean take(Intent i) {
    if (!Intent.ACTION_SEND.equals(i.getAction())) return false;
    Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
    if (u == null) return false;
    video = u;
    uploading = false;
    web.loadUrl(site + PATHS[2]);
    say("Putting the video into TikTok...");
    since = SystemClock.uptimeMillis();
    main.removeCallbacks(look);
    main.postDelayed(look, 1500);
    return true;
  }

  private final Runnable look =
      new Runnable() {
        @Override
        public void run() {
          if (video == null || web == null) return;
          if (SystemClock.uptimeMillis() - since > 45_000) say(url.contains("/login") ? "Sign in first. The video waits and goes in by itself." : "Press Select video yourself, the shared video goes in.");
          web.evaluateJavascript("window.__office ? __office.button() : ''", a -> {
            String[] p = a == null ? new String[0] : a.replace("\"", "").split(",");
            if (p.length == 2) press(Float.parseFloat(p[0]), Float.parseFloat(p[1]));
          });
          main.postDelayed(this, 800);
        }
      };

  /** Presses the button in the page, like a finger: only that opens a file. */
  private void press(float x, float y) {
    long now = SystemClock.uptimeMillis();
    if (video == null || popup != null || now - pressed < 5000) return;
    if (x < 0 || y < 0 || x > web.getWidth() || y > web.getHeight()) return;
    pressed = now;
    touch(now, MotionEvent.ACTION_DOWN, x, y);
    main.postDelayed(() -> touch(now, MotionEvent.ACTION_UP, x, y), 70);
  }

  private void touch(long from, int what, float x, float y) {
    if (web == null) return;
    MotionEvent e = MotionEvent.obtain(from, SystemClock.uptimeMillis(), what, x, y, 0);
    e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    web.dispatchTouchEvent(e);
    e.recycle();
  }

  private void given() {
    uploading = true;
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    say("The video is in. Check the caption, then press Post in the page. Keep this app open until it is posted.");
  }

  @Override
  protected void onActivityResult(int code, int result, Intent data) {
    super.onActivityResult(code, result, data);
    if (code != PICK || answer == null) return;
    Uri[] got = WebChromeClient.FileChooserParams.parseResult(result, data);
    answer.onReceiveValue(got);
    answer = null;
    if (got != null && got.length > 0 && url.contains("/upload")) given();
  }

  // ------------------------------------------------------------- the screen

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private TextView text(String s, int size) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(Color.parseColor("#B3BDC6"));
    return t;
  }

  private void say(String s) {
    if (s.contentEquals(note.getText())) return;
    note.setText(s);
    note.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
  }

  private String number() {
    return getPackageName().replaceAll("\\D", "");
  }

  private View bar() {
    LinearLayout bar = new LinearLayout(this);
    bar.setBackgroundColor(getColor(R.color.bar));
    bar.setGravity(Gravity.CENTER_VERTICAL);
    for (int i = 0; i < NAMES.length; i++) {
      String path = PATHS[i];
      tabs[i] = text(NAMES[i], 14);
      tabs[i].setGravity(Gravity.CENTER);
      tabs[i].setTypeface(Typeface.DEFAULT_BOLD);
      tabs[i].setOnClickListener(v -> go(path));
      bar.addView(tabs[i], new LinearLayout.LayoutParams(0, -1, 1));
    }
    TextView who = text(number(), 16);
    who.setTextColor(Color.parseColor("#14162A"));
    who.setTypeface(Typeface.DEFAULT_BOLD);
    who.setGravity(Gravity.CENTER);
    who.setContentDescription("More");
    GradientDrawable round = new GradientDrawable();
    round.setShape(GradientDrawable.OVAL);
    round.setColor(BLUE);
    who.setBackground(round);
    who.setOnClickListener(this::more);
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(44), dp(44));
    p.setMargins(dp(6), 0, dp(12), 0);
    bar.addView(who, p);
    return bar;
  }

  /** Leaving a page that holds a video would throw the video away. */
  private void go(String path) {
    if (!uploading) {
      open(path);
      return;
    }
    new AlertDialog.Builder(this)
        .setMessage("A video is in this page. If it is not posted yet, it is lost.")
        .setNegativeButton("Stay", null)
        .setPositiveButton("Leave", (d, w) -> open(path))
        .show();
  }

  private void open(String path) {
    shut();
    free();
    if (video == null) say("");
    web.loadUrl(site + path);
  }

  private void free() {
    uploading = false;
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  private void more(View v) {
    PopupMenu m = new PopupMenu(this, v);
    m.getMenu().add(0, 1, 0, "Studio home");
    m.getMenu().add(0, 2, 0, "Reload");
    m.getMenu().add(0, 3, 0, saved.getBoolean("phone", false) ? "Full Studio page" : "Phone size page");
    m.getMenu().add(0, 4, 0, "Send this page as a report");
    m.getMenu().add(0, 5, 0, "Sign out");
    m.setOnMenuItemClickListener(
        i -> {
          switch (i.getItemId()) {
            case 1 -> go("/tiktokstudio");
            case 2 -> { free(); web.reload(); }
            case 3 -> {
              saved.edit().putBoolean("phone", !saved.getBoolean("phone", false)).apply();
              size();
            }
            case 4 -> report();
            default -> signOut();
          }
          return true;
        });
    m.show();
  }

  private void signOut() {
    new AlertDialog.Builder(this)
        .setMessage("Sign out of this TikTok account? The other apps stay signed in.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Sign out",
            (d, w) ->
                CookieManager.getInstance()
                    .removeAllCookies(
                        x -> {
                          WebStorage.getInstance().deleteAllData();
                          CookieManager.getInstance().flush();
                          free();
                          web.clearCache(true);
                          web.loadUrl(site + "/tiktokstudio");
                          web.clearHistory();
                        }))
        .show();
  }

  @Override
  @SuppressWarnings("deprecation")
  public void onBackPressed() {
    if (popup != null) {
      if (popup.canGoBack()) popup.goBack();
      else shut();
    } else if (uploading) go(PATHS[1]);
    else if (web.canGoBack()) web.goBack();
    else moveTaskToBack(true);
  }

  // ------------------------------------------------------------- the report

  /** The names on the page and a picture of it, for the one who builds this app. No password, no cookie. */
  private void report() {
    web.evaluateJavascript("window.__office ? __office.report() : ''", a -> {
      String words;
      try {
        words = new JSONArray("[" + a + "]").optString(0);
      } catch (JSONException e) {
        words = "";
      }
      PackageInfo view = WebView.getCurrentWebViewPackage();
      String all = "TT Studio " + number() + ", " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE
          + ", WebView " + (view == null ? "?" : view.versionName) + "\n" + words;
      Bitmap b = Bitmap.createBitmap(web.getWidth(), web.getHeight(), Bitmap.Config.ARGB_8888);
      Canvas c = new Canvas(b);
      c.translate(-web.getScrollX(), -web.getScrollY());
      web.draw(c);
      try {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "TT-Studio-page.zip");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("Downloads is not there");
        try (OutputStream o = getContentResolver().openOutputStream(u);
            ZipOutputStream z = new ZipOutputStream(o)) {
          z.putNextEntry(new ZipEntry("page.txt"));
          z.write(all.getBytes(StandardCharsets.UTF_8));
          z.putNextEntry(new ZipEntry("page.jpg"));
          b.compress(Bitmap.CompressFormat.JPEG, 85, z);
        }
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Send the report"));
        say("The report is in Downloads: TT-Studio-page.zip");
      } catch (IOException | RuntimeException e) {
        say("The report could not be written");
      }
    });
  }

  // --------------------------------------------------------------- the page

  /** Studio needs its full width; the sign-in reads best in phone size. */
  private void size() {
    boolean wide = url.contains("/tiktokstudio") && !saved.getBoolean("phone", false);
    web.evaluateJavascript(script.replace("__WIDE__", wide ? "" + WIDE : "0"), null);
  }

  private void at(String u) {
    url = u;
    if (uploading && !u.contains("/upload")) {
      // TikTok goes to the list of posts once it has taken the video.
      free();
      say("TikTok left the upload page. Look under Posts if the video is there.");
    }
    if (u.contains("accounts.google.com")) say("Google does not allow its sign-in in apps like this. Use the QR code, phone, email or user name.");
    for (int i = 0; i < tabs.length; i++) tabs[i].setTextColor(u.contains(PATHS[i]) ? Color.WHITE : Color.parseColor("#B3BDC6"));
  }

  private void shut() {
    if (popup == null) return;
    middle.removeView(popup);
    popup.destroy();
    popup = null;
  }

  private final class Page extends WebViewClient {
    @Override
    public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) {
      // "Open in the app" would leave this office's sign-in.
      String s = String.valueOf(r.getUrl().getScheme());
      return !s.equals("https") && !s.equals("about") && !(debug && s.equals("http"));
    }

    @Override
    public void onPageStarted(WebView w, String u, Bitmap icon) {
      line.setVisibility(View.VISIBLE);
      if (w == web) at(u);
    }

    @Override
    public void onPageCommitVisible(WebView w, String u) {
      if (w == web) size();
    }

    @Override
    public void doUpdateVisitedHistory(WebView w, String u, boolean again) {
      if (w != web) return;
      at(u);
      size();
    }

    @Override
    public void onPageFinished(WebView w, String u) {
      line.setVisibility(View.INVISIBLE);
      if (w != web) return;
      size();
      CookieManager.getInstance().flush();
      // Signed in just now, with a video that was shared before.
      if (video != null && u.contains("/tiktokstudio") && !u.contains("/upload")) web.loadUrl(site + PATHS[2]);
    }

    @Override
    public void onReceivedError(WebView w, WebResourceRequest r, WebResourceError e) {
      if (r.isForMainFrame() && w == web) say("The page did not open. Look at the internet, then press the number and Reload.");
    }

    @Override
    public boolean onRenderProcessGone(WebView w, RenderProcessGoneDetail d) {
      String was = url;
      boolean lost = uploading;
      shut();
      free();
      fresh();
      web.loadUrl(lost || was.isEmpty() ? site + PATHS[1] : was);
      if (lost) say("Android took the page's memory during the upload. Look under Posts before you share it again.");
      return true;
    }
  }

  private final class Window extends WebChromeClient {
    @Override
    public void onProgressChanged(WebView w, int percent) {
      line.setProgress(percent);
    }

    @Override
    public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> to, FileChooserParams p) {
      if (answer != null) answer.onReceiveValue(null);
      answer = null;
      if (video != null) {
        Uri u = video;
        video = null;
        to.onReceiveValue(new Uri[] {u});
        given();
        return true;
      }
      answer = to;
      List<String> types = new ArrayList<>();
      for (String t : p.getAcceptTypes()) if (t.contains("/")) types.add(t);
      Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(types.size() == 1 ? types.get(0) : "*/*");
      if (types.size() > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
      try {
        startActivityForResult(i, PICK);
      } catch (ActivityNotFoundException e) {
        answer = null;
        return false;
      }
      return true;
    }

    @Override
    public boolean onCreateWindow(WebView w, boolean dialog, boolean gesture, Message to) {
      shut();
      popup = page();
      middle.addView(popup, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      ((WebView.WebViewTransport) to.obj).setWebView(popup);
      to.sendToTarget();
      return true;
    }

    @Override
    public void onCloseWindow(WebView w) {
      if (w == popup) shut();
    }
  }
}
