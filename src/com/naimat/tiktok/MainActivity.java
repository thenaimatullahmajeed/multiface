package com.naimat.tiktok;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.LocaleList;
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
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * TikTok Studio for one office. The page is TikTok's own, and so is the
 * sign-in; this app only keeps it apart from the other offices. It has no
 * browser inside: the phone's own WebView shows the page. An account with a
 * proxy has no other way out: without the proxy its page stays closed.
 */
public final class MainActivity extends Activity {
  private static final String SITE = "https://www.tiktok.com";
  private static final String[] NAMES = {"Stats", "Posts", "Upload", "Comments"};
  private static final String[] PATHS = {"/tiktokstudio/analytics", "/tiktokstudio/content", "/tiktokstudio/upload", "/tiktokstudio/comment"};
  /** The width that Studio is made for. */
  private static final int WIDE = 1080;
  private static final int PICK = 7;
  /** Left alone in the background for this long, the app gives its memory back. */
  private static final long REST = 3 * 60_000;

  /** A small page that shows whether the way out is really the proxy. */
  private static final String GUARD = "https://www.cloudflare.com/cdn-cgi/trace";
  private static Bridge bridge;

  private int color;
  private SharedPreferences saved;
  private LinearLayout cover;
  /** The page may open: there is no proxy, or it has proved itself. */
  private boolean safe;
  private boolean guarding;
  private int before;
  /** What MultiFace asked for: the caption, and where the answer goes. */
  private String auto;
  private PendingIntent reply;
  /** Post was pressed. From here on nothing is tried a second time. */
  private boolean posted;
  private int presses;
  private String told = "";
  private long toldAt;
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
  private final ExecutorService work = Executors.newSingleThreadExecutor();

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    saved = getSharedPreferences("studio", MODE_PRIVATE);
    debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    if (debug && getIntent().hasExtra("check")) saved.edit().putString("check", getIntent().getStringExtra("check")).apply();
    if (debug) site = saved.getString("check", SITE);
    color = getColor(R.color.office);
    String net = Proxy.choice(this);
    // Signed in with version 0.1: that was the phone's internet.
    if (net.isEmpty() && (!site.equals(SITE) || cookie())) saved.edit().putString("net", net = "direct").apply();
    Proxy way = net.equals("proxy") ? Proxy.load(this) : null;
    if (net.isEmpty() || net.equals("proxy") && way == null) {
      setup();
      finish();
      return;
    }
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
    note.setBackgroundColor(color);
    note.setTextColor(Color.parseColor("#14162A"));
    note.setVisibility(View.GONE);
    note.setOnClickListener(v -> say(""));
    root.addView(note);
    middle = new FrameLayout(this);
    root.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
    root.addView(bar(), new LinearLayout.LayoutParams(-1, dp(60)));
    setContentView(root);
    if (way == null) {
      safe = true;
      fresh();
      if (!take(getIntent())) web.loadUrl(site + "/tiktokstudio");
      return;
    }
    speak();
    if (!Web.ready()) {
      block("Update Android System WebView", "This phone's browser part is too old to be kept inside a proxy. Update it in the Play Store, then open this app again.", true);
      return;
    }
    try {
      if (bridge == null) bridge = new Bridge(way);
    } catch (IOException e) {
      offline();
      return;
    }
    take(getIntent());
    block("Checking the proxy", "", false);
    Web.only(bridge.port(), () -> {
      if (isDestroyed()) return;
      fresh();
      ask();
    }, main::post);
  }

  // -------------------------------------------------------------- the proxy

  /** The page asks for the English of the proxy's country, not for the phone's language. */
  private void speak() {
    String land = saved.getString("country", "");
    if (!land.isEmpty()) LocaleList.setDefault(new LocaleList(new Locale("en", land), Locale.ENGLISH));
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration c) {
    super.onConfigurationChanged(c);
    if (bridge == null) return;
    speak();
    if (web != null) web.dispatchConfigurationChanged(c);
  }

  /** Nothing of TikTok opens before the proxy has answered from the same country as before. */
  private void ask() {
    safe = false;
    if (bridge == null || web == null) {
      recreate();
      return;
    }
    block("Checking the proxy", "", false);
    String was = saved.getString("country", "");
    work.execute(() -> {
      String c;
      try {
        c = Proxy.country(bridge.port());
      } catch (IOException e) {
        c = "";
      }
      String got = c;
      main.post(() -> {
        if (isDestroyed()) return;
        if (got.isEmpty()) offline();
        else if (!got.equals(was)) {
          block("The proxy moved to " + Proxy.name(got), "This account was used from " + Proxy.name(was) + ". It stays closed until you choose.", true);
          tell("failed", "The proxy moved to " + Proxy.name(got) + ", so the account stays closed");
        } else {
          before = bridge.through.get();
          guarding = true;
          // One harmless page first, to see that the browser uses the door.
          web.loadUrl(GUARD);
        }
      });
    });
  }

  private void guarded(boolean ok) {
    guarding = false;
    if (!ok) offline();
    else if (bridge.through.get() > before) {
      safe = true;
      if (cover != null) middle.removeView(cover);
      web.clearHistory();
      web.loadUrl(site + (video == null ? "/tiktokstudio" : PATHS[2]));
      if (video != null) wait_();
    } else {
      block("Closed for safety", "The page did not go through the proxy, so nothing was opened.", true);
      tell("failed", "The page did not go through the proxy, so nothing was opened");
    }
  }

  private void offline() {
    safe = false;
    guarding = false;
    if (web != null) web.stopLoading();
    block("Proxy is down, this account is offline", "It does not go over to the phone's internet. Everything waits until the proxy is back.", true);
    tell(posted ? "look" : "failed", "The proxy is down, so the account stays closed");
  }

  private void block(String head, String more, boolean buttons) {
    if (cover == null) {
      cover = new LinearLayout(this);
      cover.setOrientation(LinearLayout.VERTICAL);
      cover.setGravity(Gravity.CENTER);
      cover.setPadding(dp(28), 0, dp(28), 0);
      cover.setBackgroundColor(getColor(R.color.ground));
      cover.setClickable(true);
    }
    cover.removeAllViews();
    TextView h = text(head, 22);
    h.setTextColor(Color.WHITE);
    h.setTypeface(Typeface.DEFAULT_BOLD);
    h.setGravity(Gravity.CENTER);
    cover.addView(h);
    TextView m = text(more, 15);
    m.setGravity(Gravity.CENTER);
    m.setPadding(0, dp(10), 0, dp(18));
    cover.addView(m);
    if (buttons) {
      TextView a = text("Try again", 16);
      a.setTextColor(color);
      a.setTypeface(Typeface.DEFAULT_BOLD);
      a.setPadding(dp(20), dp(14), dp(20), dp(14));
      a.setOnClickListener(v -> ask());
      cover.addView(a);
      TextView b = text("Change the internet", 16);
      b.setTypeface(Typeface.DEFAULT_BOLD);
      b.setPadding(dp(20), dp(14), dp(20), dp(14));
      b.setOnClickListener(v -> setup());
      cover.addView(b);
    }
    middle.removeView(cover);
    middle.addView(cover, new FrameLayout.LayoutParams(-1, -1));
  }

  private void setup() {
    startActivity(new Intent(this, SetupActivity.class).putExtra("pid", android.os.Process.myPid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  }

  /** TikTok's own mark of a sign-in; only whether it is there. */
  private boolean cookie() {
    String c = CookieManager.getInstance().getCookie(site);
    return c != null && c.matches("(?s).*\\bsessionid=\\w.*");
  }

  private void signed(String u) {
    int now = u.contains("/login") ? 0 : !u.contains("/tiktokstudio") ? -1 : cookie() || debug && !site.equals(SITE) ? 1 : 0;
    if (now >= 0 && now != saved.getInt("signed", -1)) saved.edit().putInt("signed", now).apply();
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
    s.setGeolocationEnabled(false);
    s.setUserAgentString(desktop(s.getUserAgentString()));
    if (bridge != null) Web.quiet(w);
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
    if (!uploading && video == null && answer == null && auto == null && web != null) {
      web.onPause();
      main.postDelayed(leave, debug ? 5000 : REST);
    }
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    main.removeCallbacksAndMessages(null);
    work.shutdown();
    if (middle != null) shut();
    if (web != null) {
      middle.removeView(web);
      web.destroy();
      web = null;
    }
    super.onDestroy();
    // The engine stays in memory as long as the process does.
    if (isFinishing() && middle != null) main.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 1200);
  }

  // ------------------------------------------------------- a shared video

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    setIntent(i);
    if (middle == null) return;
    if ("com.naimat.tiktok.STOP".equals(i.getAction())) {
      if (auto == null) return;
      video = null;
      ended();
      free();
      say(posted ? "Stopped. Look under Posts if the video is there." : "Stopped. Nothing was posted.");
      if (safe) web.loadUrl(site + PATHS[1]);
      return;
    }
    // Not even MultiFace takes a video away that a member is working on.
    if (uploading && i.hasExtra("reply") && orders(i)) {
      tell("failed", "Another video is open in this app");
      return;
    }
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
    main.removeCallbacks(leave);
    ended();
    orders(i);
    if (auto != null) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    if (!safe) return true;
    web.loadUrl(site + PATHS[2]);
    wait_();
    return true;
  }

  private void wait_() {
    tell("step", "Putting the video into TikTok");
    if (auto == null) say("Putting the video into TikTok...");
    since = SystemClock.uptimeMillis();
    main.removeCallbacks(look);
    main.postDelayed(look, 1500);
  }

  // ------------------------------------------------------ posting by itself

  /** Only MultiFace itself, known by its signature, can ask for this. */
  private boolean orders(Intent i) {
    PendingIntent p = i.getParcelableExtra("reply");
    boolean ours = p != null && "com.naimat.multiface.save".equals(p.getCreatorPackage())
        && getPackageManager().checkSignatures(getPackageName(), p.getCreatorPackage()) == PackageManager.SIGNATURE_MATCH;
    if (!ours && !(debug && i.hasExtra("description"))) return false;
    if (auto != null) return false;
    reply = p;
    posted = false;
    presses = 0;
    told = "";
    String s = String.valueOf(i.getStringExtra("description")).trim();
    // TikTok takes 4000 letters.
    auto = s.length() > 3900 ? s.substring(0, 3900) : s;
    return true;
  }

  /** Tells MultiFace how far it is, or how it ended. */
  private void tell(String state, String words) {
    if (auto == null) return;
    boolean step = state.equals("step");
    if (step && words.equals(told) && SystemClock.uptimeMillis() - toldAt < 60_000) return;
    told = words;
    toldAt = SystemClock.uptimeMillis();
    Log.i("Studio", state + ": " + words);
    say(words);
    PendingIntent to = reply;
    if (to != null) {
      try {
        to.send(this, 0, new Intent().putExtra("state", state).putExtra("text", words));
      } catch (PendingIntent.CanceledException e) {
        Log.w("Studio", "reply", e);
      }
    }
    if (step || state.equals("publish")) return;
    video = null;
    ended();
    uploading = false;
    // Done: the app closes itself, like with a swipe. A sign-in stays open for a member.
    if (to != null && !state.equals("login")) main.postDelayed(leave, state.equals("shared") ? 2500 : 4000);
  }

  private void ended() {
    auto = null;
    reply = null;
    main.removeCallbacks(post);
    main.removeCallbacks(look);
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  /** Writes the caption, waits until TikTok has the whole video, presses Post and sees it taken. */
  private final Runnable post =
      new Runnable() {
        @Override
        public void run() {
          if (auto == null || web == null) return;
          long took = SystemClock.uptimeMillis() - since;
          if (took > (posted ? 4 : 40) * 60_000L) {
            tell(posted ? "look" : "failed", posted ? "TikTok did not say if it took the video" : "TikTok did not get ready to post: " + told);
            return;
          }
          web.evaluateJavascript("window.__office ? __office.post(" + JSONObject.quote(auto) + "," + posted + ") : ''", a -> {
            if (auto == null) return;
            String[] p;
            try {
              p = new JSONArray("[" + a + "]").optString(0).split("\n", 3);
            } catch (JSONException e) {
              p = new String[0];
            }
            if (p.length == 3) answered(p[0], p[1], p[2].split(","));
          });
          main.postDelayed(this, 1500);
        }
      };

  private void answered(String state, String words, String[] at) {
    switch (state) {
      case "step" -> tell("step", words);
      case "failed" -> tell(posted ? "look" : "failed", words);
      case "shared" -> tell("shared", words);
      case "close", "press", "again" -> {
        long now = SystemClock.uptimeMillis();
        if (at.length != 2 || now - pressed < 5000) return;
        if (state.equals("press") && (posted || presses++ > 0)) return;
        if (state.equals("press")) {
          // From this moment on MultiFace never tries this video here again by itself.
          tell("publish", words);
          posted = true;
          since = now;
        }
        if (auto != null) finger(Float.parseFloat(at[0]), Float.parseFloat(at[1]));
      }
      default -> {}
    }
  }

  private final Runnable look =
      new Runnable() {
        @Override
        public void run() {
          if (video == null || web == null || !safe) return;
          long took = SystemClock.uptimeMillis() - since;
          if (auto != null && url.contains("/login") && took > 15_000) {
            tell("login", "TT Studio " + number() + " is signed out");
            return;
          }
          if (auto != null && took > 4 * 60_000) {
            tell("failed", "TikTok did not take the video");
            return;
          }
          if (auto == null && took > 45_000) say(url.contains("/login") ? "Sign in first. The video waits and goes in by itself." : "Press Select video yourself, the shared video goes in.");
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
    finger(x, y);
  }

  private void finger(float x, float y) {
    if (web == null || x < 0 || y < 0 || x > web.getWidth() || y > web.getHeight()) return;
    long now = SystemClock.uptimeMillis();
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
    if (auto != null) {
      since = SystemClock.uptimeMillis();
      tell("step", "TikTok takes the video");
      main.removeCallbacks(post);
      main.postDelayed(post, 2500);
      return;
    }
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
    round.setColor(color);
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
    if (!safe) return;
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
    m.getMenu().add(0, 6, 0, bridge == null ? "Phone internet, change" : "Proxy, " + Proxy.name(saved.getString("country", "")) + ", change");
    m.getMenu().add(0, 5, 0, "Sign out");
    m.getMenu().add(0, 7, 0, "New browser");
    m.setOnMenuItemClickListener(
        i -> {
          switch (i.getItemId()) {
            case 1 -> go("/tiktokstudio");
            case 2 -> { free(); if (safe) web.reload(); else ask(); }
            case 6 -> setup();
            case 7 -> anew();
            case 3 -> {
              saved.edit().putBoolean("phone", !saved.getBoolean("phone", false)).apply();
              size();
            }
            case 4 -> { if (safe) report(); }
            default -> signOut();
          }
          return true;
        });
    m.show();
  }

  /** For another client: sign-in, cookies, proxy and all that TikTok has stored are gone, as if just installed. */
  private void anew() {
    new AlertDialog.Builder(this)
        .setTitle("Start with a new browser?")
        .setMessage("Only for giving this app to another client. The account is signed out, and its proxy, cookies and everything that TikTok stored here are deleted. Do not use it on an account that is running.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Delete all and start new", (d, w) -> getSystemService(android.app.ActivityManager.class).clearApplicationUserData())
        .show();
  }

  private void signOut() {
    if (!safe) return;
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
                          saved.edit().putInt("signed", 0).apply();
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
    else if (safe && web.canGoBack()) web.goBack();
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
      // It is posted when Post was pressed before; else somebody or something left the page.
      if (auto != null) {
        if (u.contains("/login")) tell(posted ? "look" : "login", "TikTok asks for a new sign-in");
        else tell(posted ? "shared" : "failed", posted ? "Posted on TikTok" : "TikTok left the upload page before the post");
        free();
      } else {
        free();
        say("TikTok left the upload page. Look under Posts if the video is there.");
      }
    }
    for (int i = 0; i < tabs.length; i++) tabs[i].setTextColor(u.contains(PATHS[i]) ? Color.WHITE : Color.parseColor("#B3BDC6"));
  }

  /** Google refuses its sign-in inside apps. TikTok's own ways work, and the QR code needs no password at all. */
  private void google() {
    shut();
    if (web == null || !safe) return;
    web.stopLoading();
    new AlertDialog.Builder(this)
        .setTitle("Google's button does not work here")
        .setMessage("Google blocks its sign-in inside every app like this one. An account that was made with Google can still sign in:\n\nQR code: scan it with the TikTok app of a phone where the account is open.\n\nPhone or email: set a password once in the TikTok app, under Settings, Account, Password.")
        .setPositiveButton("QR code", (d, w) -> web.loadUrl(site + "/login/qrcode"))
        .setNeutralButton("Phone or email", (d, w) -> web.loadUrl(site + "/login/phone-or-email/email"))
        .setNegativeButton("Close", null)
        .show();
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
      if ("accounts.google.com".equals(r.getUrl().getHost()) && r.isForMainFrame()) {
        main.post(MainActivity.this::google);
        return true;
      }
      return !s.equals("https") && !s.equals("about") && !(debug && s.equals("http"));
    }

    @Override
    public void onPageStarted(WebView w, String u, Bitmap icon) {
      line.setVisibility(View.VISIBLE);
      if (u.startsWith("https://accounts.google.com/")) main.post(MainActivity.this::google);
      else if (w == web && safe) at(u);
    }

    @Override
    public void onPageCommitVisible(WebView w, String u) {
      if (w == web && safe) size();
    }

    @Override
    public void doUpdateVisitedHistory(WebView w, String u, boolean again) {
      if (w != web || !safe) return;
      at(u);
      size();
    }

    @Override
    public void onPageFinished(WebView w, String u) {
      line.setVisibility(View.INVISIBLE);
      if (w != web) return;
      if (guarding && u.equals(GUARD)) {
        guarded(true);
        return;
      }
      if (!safe) return;
      signed(u);
      size();
      CookieManager.getInstance().flush();
      // Signed in just now, with a video that was shared before.
      if (video != null && u.contains("/tiktokstudio") && !u.contains("/upload")) web.loadUrl(site + PATHS[2]);
    }

    @Override
    public void onReceivedError(WebView w, WebResourceRequest r, WebResourceError e) {
      if (!r.isForMainFrame() || w != web) return;
      if (bridge != null && e.getErrorCode() != ERROR_UNSUPPORTED_SCHEME) offline();
      else say("The page did not open. Look at the internet, then press the number and Reload.");
    }

    @Override
    public boolean onRenderProcessGone(WebView w, RenderProcessGoneDetail d) {
      String was = url;
      boolean lost = uploading;
      if (lost) tell("look", "Android took the page's memory during the upload");
      shut();
      free();
      fresh();
      if (!safe) {
        ask();
        return true;
      }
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
