package com.naimat.multiface.save;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Two pages on top of each other: the app's own screen, and behind it the
 * site, which comes to the front only to sign in or to answer a check.
 */
public final class MainActivity extends Activity implements Engine.Screen {
  private static final String HOME = "https://app.multiface.local/";

  private final Handler main = new Handler(Looper.getMainLooper());
  private Engine engine;
  private WebView ui;
  private WebView site;
  private LinearLayout front;
  private TextView title;
  /** The site in front, or empty. */
  private String showing = "";
  private boolean wasSigned;
  private boolean drawing;
  private boolean uiReady;
  private String shared = "";

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    boolean debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    if (debug && getIntent().hasExtra("check")) {
      String host = getIntent().getStringExtra("check");
      Net.check = true;
      Net.ig = host + ":8101";
      Net.tt = host + ":8102";
      Net.groq = host + ":8103";
    }
    WebView.setWebContentsDebuggingEnabled(debug);
    if (tooOld()) return;
    engine = Engine.get(this);
    FrameLayout root = new FrameLayout(this);
    site = new WebView(this);
    front = new LinearLayout(this);
    buildSite();
    root.addView(front, fill());
    ui = new WebView(this);
    buildUi();
    root.addView(ui, fill());
    setContentView(root);
    ui.loadUrl(HOME + "index.html");
    askPermissions();
    engine.attach(this);
    if (state == null) take(getIntent());
  }

  /** Both pages need a browser part from 2020 or later; the Play Store has it. */
  private boolean tooOld() {
    android.content.pm.PackageInfo p = WebView.getCurrentWebViewPackage();
    String v = p == null || p.versionName == null ? "0" : p.versionName.split("\\.")[0];
    if (v.matches("\\d+") && Integer.parseInt(v) >= 80) return false;
    TextView t = new TextView(this);
    t.setText("Update \"Android System WebView\" in the Play Store, then open MultiFace again.");
    t.setTextColor(Color.WHITE);
    t.setTextSize(18);
    t.setGravity(Gravity.CENTER);
    t.setPadding(60, 60, 60, 60);
    setContentView(t);
    return true;
  }

  private static ViewGroup.LayoutParams fill() {
    return new FrameLayout.LayoutParams(-1, -1);
  }

  private void askPermissions() {
    List<String> ask = new ArrayList<>();
    if (Build.VERSION.SDK_INT >= 33) ask.add(Manifest.permission.POST_NOTIFICATIONS);
    if (Build.VERSION.SDK_INT < 29) ask.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
    ask.removeIf(p -> checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED);
    if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 1);
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    take(i);
  }

  /** A link shared from Instagram or TikTok. */
  private void take(Intent i) {
    if (ui == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
    shared = String.valueOf(i.getStringExtra(Intent.EXTRA_TEXT));
    if (uiReady) takeShared();
  }

  private void takeShared() {
    if (shared.isEmpty()) return;
    int n = engine.add(shared);
    shared = "";
    toast(n > 0 ? "" : "nolink");
  }

  @Override
  protected void onResume() {
    super.onResume();
    changed();
  }

  @Override
  protected void onDestroy() {
    if (ui == null) {
      super.onDestroy();
      return;
    }
    engine.detach(this);
    main.removeCallbacksAndMessages(null);
    ui.destroy();
    site.destroy();
    super.onDestroy();
  }

  @Override
  @SuppressWarnings("deprecation")
  public void onBackPressed() {
    if (ui == null) {
      super.onBackPressed();
      return;
    }
    if (!showing.isEmpty()) {
      if (site.canGoBack()) site.goBack();
      else hideSite();
      return;
    }
    ui.evaluateJavascript(
        "window.goBack ? goBack() : false",
        r -> {
          if (!"true".equals(r)) moveTaskToBack(true);
        });
  }

  // -------------------------------------------------------- the app's page

  @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
  private void buildUi() {
    WebSettings s = ui.getSettings();
    s.setJavaScriptEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setTextZoom(100);
    ui.setBackgroundColor(Color.parseColor("#F5F6F8"));
    ui.setOverScrollMode(View.OVER_SCROLL_NEVER);
    ui.addJavascriptInterface(new Bridge(), "app");
    ui.setWebViewClient(
        new WebViewClient() {
          @Override
          public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            return own(r.getUrl());
          }

          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return true;
          }

          @Override
          public void onPageFinished(WebView v, String url) {
            uiReady = true;
            changed();
            takeShared();
          }
        });
  }

  /** The page and its pictures come from the app; nothing from the internet. */
  private WebResourceResponse own(Uri u) {
    String path = u.getPath() == null ? "" : u.getPath();
    try {
      if (HOME.startsWith("https://" + u.getHost())) {
        if (path.matches("/thumb/[\\w-]+")) {
          File f = new File(engine.thumbs(), path.substring(7) + ".jpg");
          return new WebResourceResponse("image/jpeg", null, new FileInputStream(f));
        }
        if (path.equals("/index.html")) return asset("index.html", "text/html");
        if (path.equals("/icon.png")) return asset("icon.png", "image/png");
      }
    } catch (IOException e) {
      // Falls through to "not there".
    }
    return new WebResourceResponse(
        "text/plain", "utf-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
  }

  private WebResourceResponse asset(String name, String type) throws IOException {
    InputStream in = getAssets().open(name);
    return new WebResourceResponse(type, "utf-8", in);
  }

  @Override
  public void changed() {
    if (drawing || !uiReady) return;
    drawing = true;
    main.postDelayed(
        () -> {
          drawing = false;
          ui.evaluateJavascript("draw(" + engine.view() + ")", null);
        },
        60);
  }

  @Override
  public void moved() {
    if (drawing || !uiReady) return;
    try {
      ui.evaluateJavascript("draw({jobs:" + engine.running() + "})", null);
    } catch (JSONException e) {
      // The next one comes in a moment.
    }
  }

  private void toast(String code) {
    if (!code.isEmpty()) ui.evaluateJavascript("said(" + JSONObject.quote(code) + ")", null);
  }

  // -------------------------------------------------------------- the site

  @SuppressLint("SetJavaScriptEnabled")
  private void buildSite() {
    front.setOrientation(LinearLayout.VERTICAL);
    front.setBackgroundColor(Color.parseColor("#0E1020"));
    LinearLayout bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    int pad = Math.round(16 * getResources().getDisplayMetrics().density);
    title = new TextView(this);
    title.setTextColor(Color.WHITE);
    title.setTextSize(15);
    title.setPadding(pad, pad, pad, pad);
    TextView close = new TextView(this);
    close.setText("Done");
    close.setTextColor(Color.parseColor("#A99CFF"));
    close.setTextSize(16);
    close.setTypeface(Typeface.DEFAULT_BOLD);
    close.setPadding(pad, pad, pad, pad);
    close.setOnClickListener(v -> hideSite());
    bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    bar.addView(close);
    front.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    front.addView(site, new LinearLayout.LayoutParams(-1, 0, 1));

    WebSettings s = site.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setMediaPlaybackRequiresUserGesture(true);
    s.setBlockNetworkImage(true);
    engine.agent = s.getUserAgentString();
    CookieManager.getInstance().setAcceptCookie(true);
    CookieManager.getInstance().setAcceptThirdPartyCookies(site, true);
    site.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            // "Open in the app" links stay unanswered: the post is read here.
            String scheme = String.valueOf(r.getUrl().getScheme());
            return !(scheme.equals("https") || Net.check && scheme.equals("http"));
          }

          @Override
          public void onPageStarted(WebView v, String url, Bitmap icon) {
            if (!showing.isEmpty()) title.setText(Uri.parse(url).getHost());
          }

          @Override
          public void onPageFinished(WebView v, String url) {
            CookieManager.getInstance().flush();
            engine.pageLoaded();
          }
        });
  }

  @Override
  public void open(String url) {
    site.getSettings().setBlockNetworkImage(true);
    site.loadUrl(url);
  }

  @Override
  public void ask(String script, Consumer<String> answer) {
    site.evaluateJavascript(script, answer::accept);
  }

  @Override
  public boolean isShowingSite() {
    return !showing.isEmpty();
  }

  private void showSite(String name, boolean login) {
    showing = name;
    wasSigned = Engine.signedIn(name);
    site.getSettings().setBlockNetworkImage(false);
    if (login) {
      String path = name.equals(Links.TT) ? "/login" : "/accounts/login/";
      site.loadUrl(Net.base(name) + path);
    } else {
      site.reload();
    }
    ui.setVisibility(View.INVISIBLE);
    watchLogin(name);
  }

  /** Goes back to the app by itself the moment the sign-in is through. */
  private void watchLogin(String name) {
    if (!showing.equals(name)) return;
    if (!wasSigned && Engine.signedIn(name)) {
      main.postDelayed(
          () -> {
            if (showing.equals(name)) hideSite();
          },
          1500);
      return;
    }
    main.postDelayed(() -> watchLogin(name), 1000);
  }

  private void hideSite() {
    String name = showing;
    showing = "";
    CookieManager.getInstance().flush();
    ui.setVisibility(View.VISIBLE);
    engine.siteReady(name);
    if (!wasSigned && Engine.signedIn(name)) toast("signed");
  }

  private void signOut(String name) {
    CookieManager m = CookieManager.getInstance();
    String base = Net.base(name);
    String all = m.getCookie(base);
    if (all != null) {
      String host = String.valueOf(Uri.parse(base).getHost()).replaceFirst("^www", "");
      for (String c : all.split(";")) {
        String gone = c.split("=")[0].trim() + "=; Max-Age=0; Path=/";
        m.setCookie(base, gone);
        m.setCookie(base, gone + "; Domain=" + host);
      }
    }
    m.flush();
    main.postDelayed(this::changed, 300);
  }

  // ------------------------------------------------- what the page can ask

  private void start(Intent i) {
    try {
      startActivity(i);
    } catch (ActivityNotFoundException | SecurityException e) {
      toast("noapp");
    }
  }

  private void copy(String text) {
    getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("text", text));
  }

  private interface Act {
    void run() throws JSONException;
  }

  private final class Bridge {
    private void act(Act a) {
      main.post(
          () -> {
            try {
              a.run();
            } catch (JSONException | RuntimeException e) {
              android.util.Log.w("MultiFaceSave", "action", e);
              toast("oops");
            }
          });
    }

    /** The big arrow: the link that was just copied. */
    @JavascriptInterface
    public void paste() {
      act(
          () -> {
            ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
            CharSequence t =
                c == null || c.getItemCount() == 0
                    ? ""
                    : c.getItemAt(0).coerceToText(MainActivity.this);
            if (engine.add(String.valueOf(t)) == 0) toast("empty");
          });
    }

    @JavascriptInterface
    public void add(String text) {
      act(
          () -> {
            if (engine.add(text) == 0) toast("nolink");
          });
    }

    @JavascriptInterface
    public void retry(int no) {
      act(() -> engine.retry(no));
    }

    @JavascriptInterface
    public void drop(int no) {
      act(() -> engine.drop(no));
    }

    @JavascriptInterface
    public void confirm(int no, boolean yes) {
      act(() -> engine.confirm(no, yes));
    }

    @JavascriptInterface
    public void signIn(String name) {
      act(() -> showSite(name, true));
    }

    @JavascriptInterface
    public void look(String name) {
      act(() -> showSite(name, false));
    }

    @JavascriptInterface
    public void signOut(String name) {
      act(() -> MainActivity.this.signOut(name));
    }

    @JavascriptInterface
    public void copy(String text) {
      act(() -> MainActivity.this.copy(text));
    }

    @JavascriptInterface
    public void open(String id, int n) {
      act(() -> start(engine.view(id, n)));
    }

    /** To the YouTube or Facebook app, or the phone's own share list. */
    @JavascriptInterface
    public void share(String id, String to, String title) {
      act(
          () -> {
            Intent i = engine.share(id);
            if (!title.isEmpty()) MainActivity.this.copy(title);
            if (to.isEmpty()) {
              start(Intent.createChooser(i, null));
              return;
            }
            i.setPackage(to);
            try {
              startActivity(i);
            } catch (ActivityNotFoundException e) {
              start(Intent.createChooser(i.setPackage(null), null));
            }
          });
    }

    /** The apps on this phone that take a video: Studios, and every Facebook with a Feed. */
    @JavascriptInterface
    public String targets() {
      JSONObject r = new JSONObject();
      try {
        JSONArray studios = new JSONArray();
        JSONArray faces = new JSONArray();
        PackageManager pm = getPackageManager();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ResolveInfo x : pm.queryIntentActivities(new Intent(Intent.ACTION_SEND).setType("video/mp4"), 0)) {
          String id = x.activityInfo.packageName;
          JSONObject o = new JSONObject().put("id", id).put("name", String.valueOf(x.activityInfo.applicationInfo.loadLabel(pm)));
          if (id.startsWith("com.naimat.studio.")) {
            if (seen.add(id)) studios.put(o);
          } else if (!id.contains("instagram") && Steps.low(String.valueOf(x.loadLabel(pm))).contains("feed") && seen.add(id)) faces.put(o);
        }
        r.put("yt", studios).put("fb", faces);
      } catch (JSONException e) {
        android.util.Log.w("MultiFaceSave", "targets", e);
      }
      return r.toString();
    }

    @JavascriptInterface
    public void saveOffice(String json) {
      act(
          () -> {
            String wrong = engine.sends.save(new JSONObject(json));
            changed();
            if (wrong.isEmpty()) ui.evaluateJavascript("officeSaved()", null);
            else toast(wrong);
          });
    }

    @JavascriptInterface
    public void dropOffice(String id) {
      act(
          () -> {
            engine.sends.dropOffice(id);
            changed();
          });
    }

    /** Puts a video next in the line; `to` is fb or yt. */
    @JavascriptInterface
    public void post(String entry, String office, String to, boolean again) {
      act(
          () -> {
            String wrong = engine.sends.add(entry, office, to, again);
            changed();
            if (wrong.equals("again")) ui.evaluateJavascript("twice()", null);
            else toast(!wrong.isEmpty() ? wrong : Poster.me == null ? "helper" : "lined");
          });
    }

    /** Opens the Studio of this account with the video; a member does the rest there. */
    @JavascriptInterface
    public void studio(String entry, String office, String title) {
      act(
          () -> {
            if (Poster.me != null && Poster.me.posting()) {
              toast("busy");
              return;
            }
            if (!title.isEmpty()) MainActivity.this.copy(title);
            try {
              startActivity(engine.share(entry).setPackage(engine.sends.office(office).getString("yt")));
              engine.sends.opened(entry, office);
              changed();
            } catch (ActivityNotFoundException e) {
              toast("noapp");
            }
          });
    }

    @JavascriptInterface
    public void release(String office, String to) {
      act(
          () -> {
            engine.sends.release(office, to);
            changed();
          });
    }

    /** What the phone still needs for days without a hand. */
    @JavascriptInterface
    public String phone() {
      JSONObject r = new JSONObject();
      try {
        r.put("helper", Poster.me != null)
            .put("notes", getSystemService(android.app.NotificationManager.class).areNotificationsEnabled())
            .put("battery", getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()))
            .put("lock", !getSystemService(android.app.KeyguardManager.class).isDeviceSecure());
      } catch (JSONException e) {
        android.util.Log.w("MultiFaceSave", "phone", e);
      }
      return r.toString();
    }

    @SuppressLint("BatteryLife")
    @JavascriptInterface
    public void allow(String what) {
      act(
          () -> {
            String s = android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS;
            Uri me = Uri.parse("package:" + getPackageName());
            switch (what) {
              case "battery" -> start(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me));
              case "notes" -> start(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()));
              case "lock" -> start(new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS));
              case "start" -> start(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
              default -> start(new Intent(s));
            }
          });
    }

    /** The night screen: nearly no light, so nothing burns into the display. */
    @JavascriptInterface
    public void dim(boolean on) {
      act(
          () -> {
            android.view.WindowManager.LayoutParams p = getWindow().getAttributes();
            p.screenBrightness = on ? 0.01f : -1f;
            getWindow().setAttributes(p);
          });
    }

    @JavascriptInterface
    public void dropSend(int no) {
      act(() -> engine.sends.drop(no));
    }

    @JavascriptInterface
    public void pause(boolean on) {
      act(
          () -> {
            if (Poster.me != null) Poster.me.pause(on);
            else getSharedPreferences("auto", 0).edit().putBoolean("paused", on).commit();
            changed();
          });
    }

    @JavascriptInterface
    public void report() {
      act(
          () -> {
            try {
              Uri u = Report.zip(MainActivity.this);
              Intent i = new Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
              i.setClipData(ClipData.newRawUri("", u));
              start(Intent.createChooser(i, null));
            } catch (IOException e) {
              toast("oops");
            }
          });
    }

    @JavascriptInterface
    public void delete(String id, boolean gallery) {
      act(() -> engine.delete(id, gallery));
    }

    @JavascriptInterface
    public void write(String id) {
      act(() -> engine.write(id));
    }

    @JavascriptInterface
    public void addKey(String name, String key) {
      act(() -> engine.addKey(name, key.trim(), e -> toast(e.isEmpty() ? "keyok" : e)));
    }

    @JavascriptInterface
    public void dropKey(int n) {
      act(() -> edit(d -> Store.list(d, "keys").remove(n)));
    }

    @JavascriptInterface
    public void dropAccount(String account) {
      act(
          () ->
              edit(
                  d -> {
                    JSONArray a = Store.list(d, "accounts");
                    for (int i = a.length() - 1; i >= 0; i--) {
                      if (a.optString(i).equals(account)) a.remove(i);
                    }
                  }));
    }

    @JavascriptInterface
    public void set(String name, String value) {
      act(
          () -> {
            edit(d -> Store.map(d, "settings").put(name, value));
            if (Poster.me != null) Poster.me.awake();
          });
    }

    private void edit(Store.Edit e) {
      engine.store.edit(e);
      changed();
    }
  }
}
