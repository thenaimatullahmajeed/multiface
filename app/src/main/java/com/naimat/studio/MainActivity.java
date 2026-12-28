package com.naimat.studio;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;

/**
 * YouTube Studio for one office. The page is Google's own, and so is the
 * sign-in; this app only keeps it apart from the other offices.
 */
public final class MainActivity extends Activity {
  private static final String HOME = "https://studio.youtube.com/";
  private static final Pattern CHANNEL =
      Pattern.compile("^https://studio\\.youtube\\.com/channel/(UC[\\w-]{22})");
  private static final String UPLOAD = "/videos/upload?d=ud";
  private static final int PICK = 7;

  private static final String GUARD = "https://www.cloudflare.com/cdn-cgi/trace";

  private static GeckoRuntime runtime;
  /** The only way out of an account with a proxy; null with the phone's internet. */
  private static Bridge bridge;
  private boolean guarded;
  private boolean guarding;
  private int before;
  private FrameLayout middle;
  private LinearLayout cover;

  private SharedPreferences saved;
  private GeckoSession session;
  private ProgressBar line;
  private TextView note;
  private final TextView[] tabs = new TextView[5];
  private boolean canGoBack;
  private String url = "";
  private GeckoView page;
  private String home = HOME;
  /** Counts the shared videos; a newer one takes the place of an older one. */
  private int turn;
  /** A shared video is on its way to Studio. */
  private boolean waiting;
  /** That video, copied to where the page may read it; null until then. */
  private File video;
  private WebExtension.Port port;
  /** What MultiFace wants done with the shared video; null when a member does the rest. */
  private JSONObject auto;
  private PendingIntent reply;
  /** The upload window is being filled in; the page must not be opened again now. */
  private boolean filling;
  private long pressed;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService work = Executors.newSingleThreadExecutor();
  private GeckoSession.PromptDelegate.FilePrompt asked;
  private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> answer;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    saved = getSharedPreferences("studio", MODE_PRIVATE);
    String net = Proxy.choice(this);
    if (net.isEmpty()) {
      setup();
      finish();
      return;
    }
    if (runtime == null && !engine(net.equals("proxy"))) {
      setup();
      finish();
      return;
    }

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(getColor(R.color.ground));
    root.setFitsSystemWindows(true);
    line = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    root.addView(line, new LinearLayout.LayoutParams(-1, dp(3)));
    note = text("", 14);
    note.setPadding(dp(16), dp(12), dp(16), dp(12));
    note.setBackgroundColor(BuildConfig.COLOR);
    note.setTextColor(Color.parseColor("#14162A"));
    note.setVisibility(View.GONE);
    root.addView(note);
    page = new GeckoView(this);
    page.coverUntilFirstPaint(getColor(R.color.ground));
    // After the keyboard closes the page is told its size once more, or its lower half stays empty.
    page.addOnLayoutChangeListener(
        (v, l, t, right, b, ol, ot, or, ob) -> {
          if (ob > ot && b - t > ob - ot + dp(120)) {
            main.postDelayed(() -> edge(1), 150);
            main.postDelayed(() -> edge(0), 350);
          }
        });
    middle = new FrameLayout(this);
    middle.addView(page, new FrameLayout.LayoutParams(-1, -1));
    root.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
    root.addView(bar(), new LinearLayout.LayoutParams(-1, dp(60)));
    setContentView(root);

    session =
        new GeckoSession(
            new GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
                .build());
    session.setContentDelegate(new Content());
    session.setNavigationDelegate(new Navigation());
    session.setProgressDelegate(new Progress());
    session.setPromptDelegate(new Prompts());
    session.open(runtime);
    page.setSession(session);
    if (BuildConfig.DEBUG && getIntent().hasExtra("check")) home = getIntent().getStringExtra("check");
    work.execute(() -> empty(new File(getCacheDir(), "video")));
    boolean shared = state == null && take(getIntent());
    runtime
        .getWebExtensionController()
        .ensureBuiltIn("resource://android/assets/studio/", "studio@naimat")
        .accept(
            x -> {
              session.getWebExtensionController().setMessageDelegate(x, new Helper(), "studio");
              start(shared);
            },
            e -> start(shared));
  }

  private boolean ready() {
    return bridge == null || guarded;
  }

  private void start(boolean shared) {
    if (!ready()) {
      ask();
      return;
    }
    if (shared) go(UPLOAD);
    else session.loadUri(home);
  }

  // ------------------------------------------------------------ the memory

  /** Nobody looks at it and nothing goes up: after 3 minutes the phone gets its memory back. */
  private final Runnable bye = this::finishAndRemoveTask;
  private long upUntil;

  @Override
  protected void onStart() {
    super.onStart();
    main.removeCallbacks(bye);
  }

  @Override
  protected void onStop() {
    if (auto == null && !waiting && answer == null && SystemClock.uptimeMillis() > upUntil) main.postDelayed(bye, 3 * 60_000);
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    main.removeCallbacksAndMessages(null);
    work.shutdown();
    if (session != null) session.close();
    super.onDestroy();
    // The engine stays in the memory as long as its process does.
    if (isFinishing() && runtime != null) new Handler(Looper.getMainLooper()).postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 1500);
  }

  private void setup() {
    startActivity(new Intent(this, SetupActivity.class).putExtra("pid", android.os.Process.myPid()));
  }

  /** The page's engine. With a proxy it is told of one door only, and never to look for another. */
  private boolean engine(boolean proxy) {
    GeckoRuntimeSettings.Builder s = new GeckoRuntimeSettings.Builder();
    if (proxy) {
      Proxy p = Proxy.load(this);
      if (p == null) return false;
      File f = new File(getFilesDir(), "engine.yaml");
      try (FileOutputStream o = new FileOutputStream(f)) {
        bridge = new Bridge(p);
        o.write(
            ("prefs:\n"
                    + "  network.proxy.type: 1\n"
                    + "  network.proxy.http: 127.0.0.1\n"
                    + "  network.proxy.http_port: " + bridge.port() + "\n"
                    + "  network.proxy.ssl: 127.0.0.1\n"
                    + "  network.proxy.ssl_port: " + bridge.port() + "\n"
                    + "  network.proxy.no_proxies_on: ''\n"
                    + "  network.proxy.failover_direct: false\n"
                    + "  network.proxy.allow_bypass: false\n"
                    + "  network.http.http3.enable: false\n"
                    + "  network.dns.disablePrefetch: true\n"
                    + "  network.dns.disablePrefetchFromHTTPS: true\n"
                    + "  network.prefetch-next: false\n"
                    + "  media.peerconnection.enabled: false\n"
                    + "  geo.enabled: false\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
      } catch (IOException e) {
        return false;
      }
      s.configFilePath(f.getPath());
    }
    // With a proxy the page has the clock and the English of the proxy's country; with the phone's
    // internet both are the phone's own, which fit already.
    String zone = proxy ? saved.getString("zone", "") : "";
    String land = proxy ? saved.getString("country", "") : "";
    if (BuildConfig.DEBUG && getIntent().hasExtra("zone")) {
      zone = getIntent().getStringExtra("zone");
      land = "GB";
    }
    if (!zone.isEmpty()) {
      Bundle env = new Bundle();
      env.putString("env0", "TZ=" + zone);
      s.extras(env);
    }
    if (!land.isEmpty()) s.locales(new String[] {"en-" + land, "en"});
    runtime = GeckoRuntime.create(getApplicationContext(), s.build());
    return true;
  }

  // -------------------------------------------------------------- the proxy

  /** Nothing opens before the proxy has answered from the same country as before. */
  private void ask() {
    guarded = false;
    block("Checking the proxy", "", false);
    String was = saved.getString("country", "");
    work.execute(
        () -> {
          String c;
          try {
            c = Proxy.country(bridge.port());
            // Set up by an older version: its clock is added now and used from the next start on.
            if (c.equals(was) && !saved.contains("zone")) saved.edit().putString("zone", Proxy.zone(bridge.port(), c)).apply();
          } catch (IOException e) {
            c = "";
          }
          String got = c;
          main.post(
              () -> {
                if (isDestroyed()) return;
                if (got.isEmpty()) offline();
                else if (!got.equals(was)) {
                  block("The proxy moved to " + Proxy.name(got), "This account was used from " + Proxy.name(was) + ". It stays closed until you choose.", true);
                } else {
                  before = bridge.through.get();
                  // One harmless page first, to see that the engine uses the door.
                  session.loadUri(GUARD);
                }
              });
        });
  }

  private void offline() {
    block("Proxy is down, this account is offline", "It does not go over to the phone's internet. Everything waits until the proxy is back.", true);
    // Before Publish is pressed: MultiFace takes another turn. The page itself knows if it was later.
    if (auto != null) tell(url.contains("d=ud") || filling ? "look" : "failed", "The proxy is down, so the account stays closed");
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
      a.setTextColor(BuildConfig.COLOR);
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
    if (cover.getParent() == null) middle.addView(cover, new FrameLayout.LayoutParams(-1, -1));
  }

  private void open() {
    if (cover != null && cover.getParent() != null) middle.removeView(cover);
    guarded = true;
    start(waiting);
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    if (session != null && take(i) && ready()) go(UPLOAD);
  }

  /** A video shared from MultiFace or the Gallery. */
  private boolean take(Intent i) {
    if ("com.naimat.studio.STOP".equals(i.getAction())) {
      if (auto != null) {
        ended();
        waiting = false;
        look(false);
        say("Stopped. The video may be a draft under Videos.");
      }
      return false;
    }
    if (!Intent.ACTION_SEND.equals(i.getAction())) return false;
    Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
    if (u == null) return false;
    int mine = ++turn;
    main.removeCallbacks(bye);
    ended();
    auto = orders(i);
    if (auto != null) {
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      main.postDelayed(slow, 6 * 60_000);
    }
    waiting = true;
    video = null;
    say("Getting the video ready for " + office() + "...");
    copy(
        u,
        f -> {
          if (mine != turn) return;
          if (f == null) {
            waiting = false;
            tell("failed", "The video could not be read");
            say("This video could not be read. Share it again.");
            return;
          }
          video = f;
          say("Putting the video into Studio...");
          if (answer != null) give();
          else look(true);
        });
    return true;
  }

  // -------------------------------------------------------------- the video

  /** The page can only read a plain file, so the video is copied first. */
  private void copy(Uri from, Consumer<File> done) {
    work.execute(
        () -> {
          File to = null;
          try {
            File dir = new File(getCacheDir(), "video/" + System.nanoTime());
            if (!dir.mkdirs()) throw new IOException("No room");
            File f = new File(dir, name(from));
            try (InputStream in = getContentResolver().openInputStream(from);
                OutputStream out = new FileOutputStream(f)) {
              if (in == null) throw new IOException("Not there");
              byte[] b = new byte[256 * 1024];
              for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            }
            if (f.length() > 0) to = f;
          } catch (IOException | RuntimeException e) {
            Log.w("Studio", "copy", e);
          }
          File got = to;
          main.post(() -> done.accept(got));
        });
  }

  private String name(Uri u) {
    String name = null;
    try (Cursor c = getContentResolver().query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (c != null && c.moveToFirst()) name = c.getString(0);
    } catch (RuntimeException e) {
      Log.w("Studio", "name", e);
    }
    name = name == null ? "" : name.replaceAll("[/\\\\:*?\"<>|\\x00-\\x1f]", " ").trim();
    return name.isEmpty() || name.startsWith(".") ? "video.mp4" : name;
  }

  private static void empty(File dir) {
    File[] all = dir.listFiles();
    if (all == null) return;
    for (File f : all) {
      if (f.isDirectory()) empty(f);
      f.delete();
    }
  }

  /** Studio has asked for a file and the shared video is there. */
  private void give() {
    GeckoResult<GeckoSession.PromptDelegate.PromptResponse> a = answer;
    GeckoSession.PromptDelegate.FilePrompt p = asked;
    File f = video;
    answer = null;
    asked = null;
    video = null;
    waiting = false;
    look(false);
    say("The video is in. Keep this app open until the upload is finished.");
    a.complete(p.confirm(this, Uri.fromFile(f)));
    if (auto == null) {
      upUntil = SystemClock.uptimeMillis() + 60 * 60_000L;
      return;
    }
    main.removeCallbacks(slow);
    filling = true;
    fill();
  }

  // ------------------------------------------------ publishing by itself

  private final Runnable slow = () -> tell("failed", "Studio did not take the video. Is this Studio signed in?");

  private final Runnable out =
      () -> {
        saved.edit().putInt("signed", 0).apply();
        tell("login", "Studio " + BuildConfig.OFFICE + " is signed out");
      };

  /** Only MultiFace itself, known by its signature, can ask for this. */
  private JSONObject orders(Intent i) {
    PendingIntent p = i.getParcelableExtra("reply");
    boolean ours = p != null && "com.naimat.multiface.save".equals(p.getCreatorPackage())
        && getPackageManager().checkSignatures(getPackageName(), p.getCreatorPackage()) == PackageManager.SIGNATURE_MATCH;
    if (!ours && !(BuildConfig.DEBUG && i.hasExtra("title"))) return null;
    reply = p;
    try {
      // Studio takes 100 letters in a title, 5000 in a description, and no < or >.
      String title = cut(String.valueOf(i.getStringExtra("title")).replaceAll("[<>\\s]+", " ").trim(), 100);
      String more = cut(String.valueOf(i.getStringExtra("description")).replaceAll("[<>]", "").trim(), 4900);
      return new JSONObject().put("title", title).put("description", more).put("kids", i.getBooleanExtra("kids", false));
    } catch (JSONException e) {
      return null;
    }
  }

  private static String cut(String s, int most) {
    if (s.length() <= most) return s;
    int at = s.lastIndexOf(' ', most);
    return s.substring(0, at > most / 2 ? at : Character.isHighSurrogate(s.charAt(most - 1)) ? most - 1 : most).trim();
  }

  private void fill() {
    if (port == null || auto == null) return;
    try {
      port.postMessage(new JSONObject().put("publish", auto));
    } catch (JSONException e) {
      Log.w("Studio", "fill", e);
    }
  }

  /** Tells MultiFace how far it is, or how it ended. */
  private void tell(String state, String text) {
    if (auto == null) return;
    boolean reply_ = reply != null;
    Log.i("Studio", state + ": " + text);
    say(text);
    if (reply != null) {
      try {
        reply.send(this, 0, new Intent().putExtra("state", state).putExtra("text", text));
      } catch (PendingIntent.CanceledException e) {
        Log.w("Studio", "reply", e);
      }
    }
    if (state.matches("shared|look|failed|login")) {
      waiting = false;
      ended();
      // Done: the app closes itself, like with a swipe. A sign-in stays open for a member.
      if (reply_ && !state.equals("login")) main.postDelayed(bye, state.equals("shared") ? 2500 : 4000);
    }
  }

  private void ended() {
    main.removeCallbacks(slow);
    auto = null;
    reply = null;
    filling = false;
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  /** Asks the page where its "Select files" button is, or to stop looking. */
  private void look(boolean on) {
    if (port == null) return;
    try {
      port.postMessage(new JSONObject().put("look", on));
    } catch (JSONException e) {
      Log.w("Studio", "look", e);
    }
  }

  /** Presses the button in the page, like a finger. */
  private void press(float x, float y) {
    long now = SystemClock.uptimeMillis();
    if (!waiting || video == null || answer != null || now - pressed < 4000) return;
    if (x < 0 || y < 0 || x > page.getWidth() || y > page.getHeight()) return;
    pressed = now;
    touch(now, MotionEvent.ACTION_DOWN, x, y);
    main.postDelayed(() -> touch(now, MotionEvent.ACTION_UP, x, y), 70);
  }

  private void touch(long from, int what, float x, float y) {
    MotionEvent e = MotionEvent.obtain(from, SystemClock.uptimeMillis(), what, x, y, 0);
    e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    page.dispatchTouchEvent(e);
    e.recycle();
  }

  private final class Helper implements WebExtension.MessageDelegate, WebExtension.PortDelegate {
    @Override
    public void onConnect(WebExtension.Port p) {
      port = p;
      p.setDelegate(this);
      if (waiting && video != null) look(true);
      // The page was loaded anew in the middle: what it did last is not known.
      else if (filling) tell("look", "Studio opened its page again during the upload");
    }

    @Override
    public void onPortMessage(Object m, WebExtension.Port p) {
      if (p != port || !(m instanceof JSONObject o)) return;
      if (o.has("state")) tell(o.optString("state"), o.optString("text"));
      else press((float) o.optDouble("x", -1), (float) o.optDouble("y", -1));
    }

    @Override
    public void onDisconnect(WebExtension.Port p) {
      if (p == port) port = null;
    }
  }

  // ------------------------------------------------------------- the screen

  private void edge(int px) {
    FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) page.getLayoutParams();
    p.bottomMargin = px;
    page.setLayoutParams(p);
  }

  private String office() {
    String n = saved.getString("name", "");
    return n.isEmpty() ? "Office " + BuildConfig.OFFICE : n;
  }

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
    note.setText(s);
    note.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
  }

  private View bar() {
    LinearLayout bar = new LinearLayout(this);
    bar.setBackgroundColor(getColor(R.color.bar));
    bar.setGravity(Gravity.CENTER_VERTICAL);
    String[] names = {"Stats", "Shorts", "Videos", "Upload", "Earnings"};
    String[] to = {"/analytics/tab-overview/period-default", "/videos/short", "/videos/upload", "/videos/upload?d=ud", "/monetization"};
    for (int i = 0; i < names.length; i++) {
      String path = to[i];
      tabs[i] = text(names[i], 13);
      tabs[i].setMaxLines(1);
      tabs[i].setGravity(Gravity.CENTER);
      tabs[i].setTypeface(Typeface.DEFAULT_BOLD);
      tabs[i].setOnClickListener(v -> go(path));
      bar.addView(tabs[i], new LinearLayout.LayoutParams(0, -1, 1));
    }
    TextView who = text(String.valueOf(BuildConfig.OFFICE), 16);
    who.setTextColor(Color.parseColor("#14162A"));
    who.setTypeface(Typeface.DEFAULT_BOLD);
    who.setGravity(Gravity.CENTER);
    who.setContentDescription("Office " + BuildConfig.OFFICE + ", more");
    GradientDrawable round = new GradientDrawable();
    round.setShape(GradientDrawable.OVAL);
    round.setColor(BuildConfig.COLOR);
    who.setBackground(round);
    who.setOnClickListener(this::more);
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(44), dp(44));
    p.setMargins(dp(6), 0, dp(12), 0);
    bar.addView(who, p);
    return bar;
  }

  private void more(View v) {
    PopupMenu m = new PopupMenu(this, v);
    m.getMenu().add(0, 1, 0, "Home");
    m.getMenu().add(0, 2, 0, "Reload");
    m.getMenu().add(0, 3, 0, saved.getBoolean("phone", false) ? "Full Studio page" : "Phone size page");
    m.getMenu().add(0, 5, 0, bridge == null ? "Phone internet, change" : "Proxy, " + Proxy.name(saved.getString("country", "")) + ", change");
    m.getMenu().add(0, 4, 0, "Sign out of " + office());
    m.getMenu().add(0, 6, 0, "New browser");
    m.setOnMenuItemClickListener(
        i -> {
          switch (i.getItemId()) {
            case 1 -> { if (ready()) session.loadUri(home); }
            case 2 -> { if (ready()) session.reload(); else ask(); }
            case 5 -> setup();
            case 6 -> anew();
            case 3 -> {
              saved.edit().putBoolean("phone", !saved.getBoolean("phone", false)).apply();
              size(url);
              session.reload();
            }
            default -> signOut();
          }
          return true;
        });
    m.show();
  }

  /** For another client: sign-in, cookies, proxy and all that sites have stored are gone, as if just installed. */
  private void anew() {
    new AlertDialog.Builder(this)
        .setTitle("Start with a new browser?")
        .setMessage("Only for giving this app to another client. " + office() + " is signed out, and its proxy, cookies and everything that sites stored here are deleted. Do not use it on an account that is running.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Delete all and start new", (d, w) -> getSystemService(android.app.ActivityManager.class).clearApplicationUserData())
        .show();
  }

  private void signOut() {
    new AlertDialog.Builder(this)
        .setMessage("Sign out of " + office() + "? The other offices stay signed in.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Sign out",
            (d, w) ->
                runtime
                    .getStorageController()
                    .clearData(StorageController.ClearFlags.ALL)
                    .accept(
                        x -> {
                          saved.edit().remove("channel").putInt("signed", 0).apply();
                          session.loadUri(home);
                        }))
        .show();
  }

  /** A part of Studio, once the channel is known; before that the sign-in. */
  private void go(String path) {
    if (!ready()) return;
    String channel = saved.getString("channel", "");
    if (!home.equals(HOME)) session.loadUri(home + path);
    else session.loadUri(channel.isEmpty() ? HOME : HOME + "channel/" + channel + path);
  }

  /** Google's sign-in reads best in phone size; Studio needs its full page. */
  private void size(String to) {
    boolean studio = to.startsWith(home) && !saved.getBoolean("phone", false);
    GeckoSessionSettings s = session.getSettings();
    s.setViewportMode(
        studio ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
  }

  private void at(String u) {
    if (!ready()) return;
    if (url.contains("d=ud") && !u.contains("d=ud") && !waiting) say("");
    url = u;
    if (BuildConfig.DEBUG && !home.equals(HOME) && u.startsWith(home)) saved.edit().putInt("signed", 1).apply();
    Matcher m = CHANNEL.matcher(u);
    if (m.find()) {
      boolean first = saved.getString("channel", "").isEmpty();
      saved.edit().putString("channel", m.group(1)).putInt("signed", 1).apply();
      // Signed in just now, with a video that was shared before.
      if (first && waiting) go(UPLOAD);
    }
    int on = u.contains("/analytics") ? 0 : u.contains("/videos/short") ? 1 : u.contains("d=ud") ? 3 : u.contains("/videos") ? 2 : u.contains("/monetization") ? 4 : -1;
    for (int i = 0; i < tabs.length; i++) {
      tabs[i].setTextColor(i == on ? Color.WHITE : Color.parseColor("#B3BDC6"));
    }
  }

  @Override
  @SuppressWarnings("deprecation")
  public void onBackPressed() {
    if (canGoBack) session.goBack();
    else moveTaskToBack(true);
  }

  // --------------------------------------------------------------- the page

  private final class Content implements GeckoSession.ContentDelegate {
    @Override
    public void onCrash(GeckoSession s) {
      again(s);
    }

    @Override
    public void onKill(GeckoSession s) {
      again(s);
    }

    private void again(GeckoSession s) {
      s.open(runtime);
      s.loadUri(url.isEmpty() ? HOME : url);
    }
  }

  private final class Navigation implements GeckoSession.NavigationDelegate {
    @Override
    public void onLocationChange(
        GeckoSession s, String u, List<GeckoSession.PermissionDelegate.ContentPermission> p, Boolean gesture) {
      if (u != null) at(u);
      // Studio sent the page to Google's sign-in: a member has to do that.
      main.removeCallbacks(out);
      if (u != null && u.startsWith("https://accounts.google.com/")) main.postDelayed(out, 20_000);
    }

    @Override
    public void onCanGoBack(GeckoSession s, boolean can) {
      canGoBack = can;
    }

    @Override
    public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest r) {
      // "Open in the app" links would leave this office's sign-in.
      if (!ready() && !r.uri.equals(GUARD) && !r.uri.startsWith("about:")) return GeckoResult.deny();
      if (!r.uri.startsWith("https://") && !(BuildConfig.DEBUG && r.uri.startsWith("http://")) && !r.uri.startsWith("about:")) return GeckoResult.deny();
      size(r.uri);
      return GeckoResult.allow();
    }

    @Override
    public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String u) {
      s.loadUri(u);
      return null;
    }

    @Override
    public GeckoResult<String> onLoadError(GeckoSession s, String u, WebRequestError e) {
      if (bridge != null) {
        offline();
        guarded = false;
        return null;
      }
      say(e.category == WebRequestError.ERROR_CATEGORY_NETWORK ? "No internet. Press the number, then Reload." : "The page did not open. Press the number, then Reload.");
      return null;
    }
  }

  private final class Progress implements GeckoSession.ProgressDelegate {
    @Override
    public void onPageStart(GeckoSession s, String u) {
      guarding = u.equals(GUARD);
      if (!waiting) say("");
      line.setVisibility(View.VISIBLE);
    }

    @Override
    public void onProgressChange(GeckoSession s, int percent) {
      line.setProgress(percent);
    }

    @Override
    public void onPageStop(GeckoSession s, boolean ok) {
      if (guarding && !ready()) {
        guarding = false;
        if (!ok) {
          offline();
          return;
        }
        if (bridge.through.get() > before) main.post(MainActivity.this::open);
        else block("Closed for safety", "The page did not go through the proxy, so nothing was opened.", true);
      }
      line.setVisibility(View.INVISIBLE);
    }
  }

  private final class Prompts implements GeckoSession.PromptDelegate {
    @Override
    public GeckoResult<PromptResponse> onFilePrompt(GeckoSession s, FilePrompt p) {
      asked = p;
      answer = new GeckoResult<>();
      GeckoResult<PromptResponse> later = answer;
      if (waiting) {
        if (video != null) give();
        return later;
      }
      Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
      if (p.mimeTypes != null && p.mimeTypes.length > 0) i.putExtra(Intent.EXTRA_MIME_TYPES, p.mimeTypes);
      try {
        startActivityForResult(i, PICK);
      } catch (ActivityNotFoundException e) {
        answer = null;
        asked = null;
        return GeckoResult.fromValue(p.dismiss());
      }
      return later;
    }

    @Override
    public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession s, AlertPrompt p) {
      GeckoResult<PromptResponse> r = new GeckoResult<>();
      new AlertDialog.Builder(MainActivity.this)
          .setMessage(p.message)
          .setPositiveButton("OK", null)
          .setOnDismissListener(d -> r.complete(p.dismiss()))
          .show();
      return r;
    }

    @Override
    public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession s, ButtonPrompt p) {
      GeckoResult<PromptResponse> r = new GeckoResult<>();
      new AlertDialog.Builder(MainActivity.this)
          .setMessage(p.message)
          .setCancelable(false)
          .setNegativeButton("Cancel", (d, w) -> r.complete(p.confirm(ButtonPrompt.Type.NEGATIVE)))
          .setPositiveButton("OK", (d, w) -> r.complete(p.confirm(ButtonPrompt.Type.POSITIVE)))
          .show();
      return r;
    }

    @Override
    public GeckoResult<PromptResponse> onBeforeUnloadPrompt(GeckoSession s, BeforeUnloadPrompt p) {
      if (auto != null) {
        // Another upload is still running here: it is not cut off, this video comes later.
        tell("failed", "Another upload is still running in this Studio");
        return GeckoResult.fromValue(p.confirm(AllowOrDeny.DENY));
      }
      GeckoResult<PromptResponse> r = new GeckoResult<>();
      new AlertDialog.Builder(MainActivity.this)
          .setMessage("Leave this page? An upload that is still running stops.")
          .setCancelable(false)
          .setNegativeButton("Stay", (d, w) -> r.complete(p.confirm(AllowOrDeny.DENY)))
          .setPositiveButton("Leave", (d, w) -> r.complete(p.confirm(AllowOrDeny.ALLOW)))
          .show();
      return r;
    }

    @Override
    public GeckoResult<PromptResponse> onChoicePrompt(GeckoSession s, ChoicePrompt p) {
      GeckoResult<PromptResponse> r = new GeckoResult<>();
      String[] names = new String[p.choices.length];
      for (int i = 0; i < names.length; i++) names[i] = p.choices[i].label;
      boolean[] done = {false};
      new AlertDialog.Builder(MainActivity.this)
          .setItems(
              names,
              (d, i) -> {
                done[0] = true;
                r.complete(p.confirm(p.choices[i]));
              })
          .setOnDismissListener(
              d -> {
                if (!done[0]) r.complete(p.dismiss());
              })
          .show();
      return r;
    }
  }

  @Override
  protected void onActivityResult(int code, int result, Intent data) {
    super.onActivityResult(code, result, data);
    if (code != PICK || answer == null) return;
    GeckoResult<GeckoSession.PromptDelegate.PromptResponse> a = answer;
    GeckoSession.PromptDelegate.FilePrompt p = asked;
    answer = null;
    asked = null;
    if (result != RESULT_OK || data == null || data.getData() == null) {
      a.complete(p.dismiss());
      return;
    }
    say("Getting the file ready...");
    copy(
        data.getData(),
        f -> {
          say(f == null ? "This file could not be read. Choose it again." : "The file is in. Keep this app open until the upload is finished.");
          if (f != null) upUntil = SystemClock.uptimeMillis() + 60 * 60_000L;
          a.complete(f == null ? p.dismiss() : p.confirm(this, Uri.fromFile(f)));
        });
  }
}
