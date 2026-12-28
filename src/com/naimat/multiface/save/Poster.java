package com.naimat.multiface.save;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Does in the Facebook app what a member does with a finger, for one job at a time. */
public final class Poster extends AccessibilityService {
  static final String STUDIO = "studio";
  /** A Studio that says nothing for this long is given up. */
  private static final long SILENT = 12 * 60_000;
  private static final String CHANNEL = "team";
  private static final long STUCK = 45_000;
  private static final long SHARE_WAIT = 150_000;

  static Poster me;

  private final Handler main = new Handler(Looper.getMainLooper());
  private final Handler clocks = new Handler(Looper.getMainLooper());
  private Send job;
  private Steps steps;
  private boolean running;
  private boolean paused;
  private boolean held;
  private boolean online = true;
  private Button stripPause;
  private int tries;
  private long moved;
  private long pressed;
  private String screen = "";
  private String said = "";
  private long sharedAt;
  private LinearLayout strip;
  private View point;
  private TextView stripText;
  private final List<AccessibilityNodeInfo> nodes = new ArrayList<>();

  @Override
  protected void onServiceConnected() {
    me = this;
    NotificationManager m = getSystemService(NotificationManager.class);
    m.createNotificationChannel(new NotificationChannel(CHANNEL, "Posts", NotificationManager.IMPORTANCE_HIGH));
    getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(net, main);
    hush(false);
    carryOn();
    Watch.start(this);
    Watch.look(this);
    reader = new Reader(this, Engine.get(this));
    Engine.get(this).reader(reader);
    Engine.get(this).changed();
  }

  private Reader reader;

  /** After the phone or the app started again: goes on with the post that was open. */
  private void carryOn() {
    SharedPreferences p = getSharedPreferences("auto", 0);
    paused = p.getBoolean("paused", false);
    String stage = p.getString("stage", "");
    clocks.removeCallbacksAndMessages(null);
    clocks.postDelayed(this::clock, 3000);
    awake();
    if (stage.isEmpty()) return;
    job = new Send(p.getInt("jNo", 0), "", p.getString("jTo", "fb"), p.getString("jApp", ""), p.getString("jPage", ""), p.getString("jTitle", ""), p.getString("jCaption", ""), p.getBoolean("jKids", false), Uri.parse(p.getString("jVideo", "")), false);
    Report.start(this, job);
    Report.line("Started again, it was at: " + stage);
    if (stage.equals("shared")) {
      end("Look at the Page", "The phone started again right after the last press. It is not posted a second time by itself.");
      return;
    }
    if (job.studio()) {
      // Studio may still be at it; it is heard for a while before the video goes again.
      running = true;
      pilot().say(job.no(), "Carrying on after the restart");
      main.postDelayed(this::go, 90_000);
    } else {
      pilot().say(job.no(), "Carrying on after the restart");
      main.postDelayed(this::go, 5000);
    }
  }

  private Pilot pilot() {
    return Engine.get(this).pilot;
  }

  /** Looks at the line again and again; a post starts when its time has come. */
  private void clock() {
    pilot().tick();
    clocks.postDelayed(this::clock, 10_000);
  }

  boolean running(int no) {
    return job != null && job.no() == no;
  }

  void stop() {
    if (job == null) return;
    if (job.studio() && running) {
      String base = Studios.base(job.to());
      startActivity(new Intent().setComponent(new ComponentName(job.app(), base + ".MainActivity")).setAction(base + ".STOP").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      boolean late = getSharedPreferences("auto", 0).getString("stage", "").equals("shared");
      end(late ? "Look at the channel" : "Stopped", late ? "Publish was already pressed." : "You stopped it. Nothing was published, the video may be a draft in Studio.");
      return;
    }
    boolean shared = steps != null && steps.shared;
    end(shared ? "Look at the Page" : "Stopped", shared ? "Share now was already pressed." : "You stopped it. Nothing was posted.");
  }

  private void stage(String now) {
    getSharedPreferences("auto", 0).edit().putString("stage", now).commit();
  }

  private final ConnectivityManager.NetworkCallback net =
      new ConnectivityManager.NetworkCallback() {
        @Override
        public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
          net(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
        }

        @Override
        public void onLost(Network n) {
          net(false);
        }
      };

  private long lostAt;

  private void net(boolean now) {
    if (now == online) return;
    online = now;
    long t = SystemClock.elapsedRealtime();
    if (!now) lostAt = t;
    else if (lostAt > 0 && t - lostAt > 120_000) pilot().note("No internet for " + (t - lostAt) / 60_000 + " minutes", "The posts waited, none was lost.");
    Engine.get(this).changed();
  }

  /** Pause keeps everything where it is; the same button goes on from there. */
  void pause(boolean on) {
    paused = on;
    getSharedPreferences("auto", 0).edit().putBoolean("paused", on).commit();
    Report.line(on ? "Paused" : "Resumed");
    if (stripPause != null) stripPause.setText(on ? "Resume" : "Pause");
    if (job != null && running && on) say("Paused");
    Engine.get(this).changed();
    if (!on) pilot().tick();
  }

  /** Nothing stands in the way of a new post. */
  boolean free() {
    return !paused && job == null && online;
  }

  boolean locked() {
    return getSystemService(android.app.KeyguardManager.class).isKeyguardLocked();
  }

  /** "Screen always on": a point on the screen that keeps it awake, whichever app is in front. */
  void awake() {
    boolean on = Engine.get(this).store.setting("awake").equals("1");
    WindowManager w = getSystemService(WindowManager.class);
    if (on == (point != null)) return;
    if (!on) {
      w.removeView(point);
      point = null;
      return;
    }
    point = new View(this);
    WindowManager.LayoutParams p =
        new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT);
    p.gravity = Gravity.TOP | Gravity.START;
    w.addView(point, p);
  }

  /** True while nothing may be touched: paused, or without internet. */
  private boolean holding() {
    if (steps != null && steps.shared) return false;
    boolean now = paused || !online;
    if (now) {
      say(paused ? "Paused" : "No internet, waiting for it");
      moved = SystemClock.uptimeMillis();
    }
    if (now != held) {
      held = now;
      getSoftKeyboardController().setShowMode(now ? SHOW_MODE_AUTO : SHOW_MODE_HIDDEN);
      if (!now) {
        Report.line("Going on");
        lastMove = "";
        moved = SystemClock.uptimeMillis();
      }
    }
    return now;
  }

  @Override
  public void onDestroy() {
    me = null;
    hush(false);
    Engine.get(this).reader(null);
    Watch.look(this);
    clocks.removeCallbacksAndMessages(null);
    getSystemService(ConnectivityManager.class).unregisterNetworkCallback(net);
    Engine.get(this).changed();
    super.onDestroy();
  }

  /** Someone uses another app: the next post waits until it lies still for 2 minutes. */
  private long touched;
  private String touchedApp = "";
  /** Someone writes in MultiFace itself; a look around there stops nothing. */
  private long typed;
  private long ended;

  @Override
  public void onAccessibilityEvent(AccessibilityEvent e) {
    if (job != null || e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
    String app = String.valueOf(e.getPackageName());
    long now = SystemClock.uptimeMillis();
    if (app.equals(getPackageName())) {
      if (e.getEventType() == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) typed = now;
      return;
    }
    // The page of a post that was just made still moves for a moment, and the keyboard belongs to no app.
    if (now - ended < 12_000 || app.equals("com.android.systemui") || app.equals("android") || app.startsWith("com.naimat.")) return;
    if (String.valueOf(android.provider.Settings.Secure.getString(getContentResolver(), "default_input_method")).startsWith(app + "/")) return;
    touched = now;
    touchedApp = app;
  }

  boolean still() {
    return waits().isEmpty();
  }

  /** Why a post whose time has come is not made this moment; "" when nothing is in its way. */
  String waits() {
    long now = SystemClock.uptimeMillis();
    if (locked()) return "The phone is locked";
    if (typed > 0 && now - typed < 40_000) return "You are writing in MultiFace";
    if (touched > 0 && now - touched < 120_000) {
      String name = touchedApp;
      try {
        name = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(touchedApp, 0)));
      } catch (PackageManager.NameNotFoundException e) {
        name = "another app";
      }
      return "You are using " + name;
    }
    return "";
  }

  /** "Start it now": nobody uses the phone after all. */
  void hurry() {
    touched = typed = 0;
    pilot().tick();
  }

  /** No video plays aloud in the office; calls still ring. */
  private void hush(boolean on) {
    android.media.AudioManager a = getSystemService(android.media.AudioManager.class);
    SharedPreferences p = getSharedPreferences("auto", 0);
    int music = android.media.AudioManager.STREAM_MUSIC;
    try {
      if (on && !p.getBoolean("hushed", false) && !Engine.get(this).store.setting("sound").equals("1") && !a.isStreamMute(music)) {
        a.adjustStreamVolume(music, android.media.AudioManager.ADJUST_MUTE, 0);
        p.edit().putBoolean("hushed", true).commit();
      } else if (!on && p.getBoolean("hushed", false)) {
        a.adjustStreamVolume(music, android.media.AudioManager.ADJUST_UNMUTE, 0);
        p.edit().putBoolean("hushed", false).commit();
      }
    } catch (SecurityException e) {
      Log.w("MultiFacePost", "sound", e);
    }
  }

  boolean online() {
    return online;
  }

  @Override
  public void onInterrupt() {}

  /** Busy with Facebook's screen right now. */
  boolean posting() {
    return running;
  }

  boolean busy() {
    return job != null;
  }

  // ------------------------------------------------------ before the posting

  void begin(Send j) {
    if (job != null) return;
    job = j;
    Report.start(this, j);
    hush(true);
    if (j.test()) {
      running = true;
      held = false;
      tries = 0;
      getSoftKeyboardController().setShowMode(SHOW_MODE_HIDDEN);
      strip();
      open();
      return;
    }
    getSharedPreferences("auto", 0).edit().putInt("jNo", j.no()).putString("jTo", j.to()).putString("jTitle", j.title()).putBoolean("jKids", j.kids()).putString("jApp", j.app()).putString("jPage", j.page()).putString("jCaption", j.caption())
        .putString("jVideo", j.video().toString()).putString("stage", "running").commit();
    go();
  }

  private Notification.Builder note(String title, String text) {
    PendingIntent open =
        PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_upload)
        .setContentTitle(title)
        .setContentText(text)
        .setContentIntent(open);
  }

  /** One notice for each thing that needs a hand; the same one is not shown twice. */
  void tell(String tag, String title, String text) {
    getSystemService(NotificationManager.class)
        .notify(tag, 7, note(title, text).setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setOnlyAlertOnce(true).build());
  }

  void untell(String tag) {
    getSystemService(NotificationManager.class).cancel(tag, 7);
  }

  // ------------------------------------------------------------- the posting

  private void go() {
    main.removeCallbacksAndMessages(null);
    running = true;
    held = false;
    stage("running");
    tries = 0;
    sharedAt = 0;
    if (job.studio()) {
      toStudio();
      return;
    }
    getSoftKeyboardController().setShowMode(SHOW_MODE_HIDDEN);
    strip();
    open();
  }

  /** The account's own Studio uploads and publishes; it tells every step. */
  private void toStudio() {
    if (!running) return;
    if (paused || !online) {
      say(paused ? "Paused" : "No internet, waiting for it");
      main.postDelayed(this::toStudio, 1000);
      return;
    }
    Intent back = new Intent(this, Answer.class).setAction(STUDIO).putExtra("no", job.no());
    Intent i =
        new Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .setComponent(new ComponentName(job.app(), Studios.base(job.to()) + ".MainActivity"))
            .putExtra(Intent.EXTRA_STREAM, job.video())
            .putExtra("title", job.title())
            .putExtra("description", job.caption())
            .putExtra("kids", job.kids())
            .putExtra("reply", PendingIntent.getBroadcast(this, 2, back, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
    i.setClipData(android.content.ClipData.newRawUri("", job.video()));
    say("Opening Studio");
    try {
      startActivity(i);
    } catch (RuntimeException e) {
      end("Did not work", "Studio did not open: " + e.getMessage());
      return;
    }
    listen();
  }

  private void listen() {
    main.removeCallbacksAndMessages(null);
    boolean late = getSharedPreferences("auto", 0).getString("stage", "").equals("shared");
    main.postDelayed(() -> end(late ? "Look at the channel" : "Did not work", "Studio stopped answering at: " + said), SILENT);
  }

  /** Studio's word: a step, "publish" right before its last press, or how it ended. */
  void studio(int no, String state, String text) {
    if (job == null || !job.studio() || job.no() != no || !running) return;
    listen();
    switch (state) {
      case "publish" -> {
        pilot().pressed(no);
        stage("shared");
        say(text);
      }
      case "shared" -> end("Shared", text);
      case "look" -> end("Look at the channel", text);
      case "login" -> end("Signed out", text);
      case "failed" -> end("Did not work", text);
      default -> say(text);
    }
  }

  /** Opens "Feed" of the chosen app, the only way that shows the Page name. */
  private void open() {
    if (!running) return;
    if (holding()) {
      main.postDelayed(this::open, 1000);
      return;
    }
    tries++;
    steps = new Steps(job.page(), job.caption());
    refused = "";
    screen = "";
    pressed = 0;
    moved = SystemClock.uptimeMillis();
    Intent i = new Intent(Intent.ACTION_SEND).setType("video/mp4").setPackage(job.app());
    ComponentName feed = null;
    List<String> all = new ArrayList<>();
    PackageManager pm = getPackageManager();
    for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
      String name = String.valueOf(r.loadLabel(pm));
      all.add(name);
      boolean exact = Steps.same(name, "Feed");
      if (exact || feed == null && Steps.low(name).contains("feed")) {
        feed = new ComponentName(r.activityInfo.packageName, r.activityInfo.name);
      }
    }
    Report.line("Opening " + job.app() + ", takes videos as " + all);
    if (feed == null) {
      end("Not posted", "This Facebook app is not on the phone, or has no Feed to share to");
      return;
    }
    i.setComponent(feed).putExtra(Intent.EXTRA_STREAM, job.video()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    i.setClipData(android.content.ClipData.newRawUri("", job.video()));
    say("Opening Facebook");
    try {
      // First in the app's own window, which can be closed after the post; if that does not do, in Facebook's.
      if (tries == 1) Door.open(this, i);
      else startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    } catch (RuntimeException e) {
      end("Did not work", "The app did not open: " + e.getMessage());
      return;
    }
    main.postDelayed(this::look, 1500);
  }

  private void look() {
    if (!running) return;
    if (holding()) {
      main.postDelayed(this::look, 1000);
      return;
    }
    long now = SystemClock.uptimeMillis();
    List<Steps.Item> all = read();
    String seen = names(all);
    if (!seen.equals(screen)) {
      screen = seen;
      Report.screen(all);
    }
    if (steps.shared && all.isEmpty()) {
      // Facebook closed itself after taking the video.
      done();
      return;
    }
    Steps.Move m = steps.next(all);
    if (!m.say().isEmpty()) say(m.say());
    if (job.test() && steps.pageSeen) {
      end("Shared", "");
      return;
    }
    switch (m.what()) {
      case SIGNED_OUT -> {
        picture("signed-out");
        end("Signed out", m.say());
        return;
      }
      case WRONG_PAGE, BOOST_ON -> {
        // A slow phone may show an old page first, so it is looked at a second time from the start.
        if (m.what() == Steps.Do.WRONG_PAGE && tries < 2) {
          again();
          return;
        }
        picture(m.what().name());
        end("Not posted", m.say());
        return;
      }
      case DONE -> {
        done();
        return;
      }
      case WAIT -> {
        if (steps.shared && now - sharedAt > SHARE_WAIT) {
          picture("after-share");
          end("Look at the Page", "Share now was pressed, but Facebook did not go on. It is not pressed again, so nothing is posted twice.");
          return;
        }
        boolean preparing = m.say().equals("Waiting for Share now") || m.say().equals("Waiting for Next");
        if (!steps.shared && now - moved > (preparing ? SHARE_WAIT : STUCK)) {
          again();
          return;
        }
      }
      case PRESS, TYPE, SHARE -> {
        if (now - pressed > 1800) {
          pressed = now;
          act(m);
        }
        if (!steps.shared && now - moved > STUCK) {
          again();
          return;
        }
      }
    }
    main.postDelayed(this::look, 500);
  }

  private String lastMove = "";

  private void act(Steps.Move m) {
    AccessibilityNodeInfo n = nodes.get(m.item());
    String key = m.what() + m.say();
    if (!key.equals(lastMove)) moved = SystemClock.uptimeMillis();
    lastMove = key;
    if (m.what() == Steps.Do.TYPE) {
      Bundle b = new Bundle();
      b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, job.caption());
      n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
      boolean ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
      Report.line("Caption written: " + ok);
      return;
    }
    if (m.what() == Steps.Do.SHARE) {
      // From here on it counts as posted, whatever happens.
      steps.shared = true;
      pilot().pressed(job.no());
      stage("shared");
      sharedAt = SystemClock.uptimeMillis();
      picture("before-share");
      main.postDelayed(() -> press(n, "Share now"), 700);
      return;
    }
    press(n, m.say());
  }

  private String refused = "";

  /**
   * Presses a button through Android, not by its place. A slow phone may press and still answer
   * "no", so a finger's touch follows only when the button was refused before and is, looked at
   * anew, still the same one at the same place. Share now is never pressed a second time.
   */
  private void press(AccessibilityNodeInfo n, String why) {
    boolean share = steps != null && steps.shared;
    Rect was = new Rect();
    n.getBoundsInScreen(was);
    String name = text(n.getText()) + text(n.getContentDescription());
    boolean asked = false;
    if (!refused.equals(why)) {
      AccessibilityNodeInfo p = n;
      for (int i = 0; p != null && i < 6; i++, p = p.getParent()) {
        if (!p.isClickable() || !p.isEnabled()) continue;
        asked = true;
        boolean ok = p.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Report.line("Pressed: " + why + ", " + ok);
        if (ok) return;
        break;
      }
    }
    if (asked) {
      refused = why;
      return;
    }
    refused = "";
    Rect now = new Rect();
    if (!n.refresh() || !n.isVisibleToUser() || !name.equals(text(n.getText()) + text(n.getContentDescription()))) return;
    n.getBoundsInScreen(now);
    if (!now.equals(was) || !share && atShare(now)) return;
    Path at = new Path();
    at.moveTo(Math.max(1, now.exactCenterX()), Math.max(1, now.exactCenterY()));
    dispatchGesture(
        new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(at, 0, 60)).build(), null, null);
    Report.line("Touched: " + why);
  }

  /** Whether "Share now" lies there on the screen of this very moment. */
  private boolean atShare(Rect r) {
    for (Steps.Item i : read()) if (i.is("Share now") && i.bottom() > r.top && i.top() < r.bottom) return true;
    return false;
  }

  /** An unknown screen: the app is closed and opened again, never after Share now. */
  private void again() {
    picture("stuck-" + tries);
    if (steps.lastPage && !Steps.lastPage(read())) {
      // It was at Share now, and that page went away: it may have been posted, so it is not opened again.
      pilot().pressed(job.no());
      end("Look at the Page", "Facebook closed its last page by itself. It may be posted.");
      return;
    }
    Report.line("Stuck at: " + said);
    if (tries >= 2) {
      end("Did not work", "Stopped twice at: " + said + ". Nothing was posted.");
      return;
    }
    pilot().note("Facebook was opened a second time", job.page() + ", at: " + said);
    say("New screen, opening the app again");
    Door.shut(this);
    performGlobalAction(GLOBAL_ACTION_HOME);
    main.postDelayed(
        () -> {
          getSystemService(ActivityManager.class).killBackgroundProcesses(job.app());
          main.postDelayed(this::open, 1500);
        },
        1500);
  }

  private void done() {
    picture("after-share");
    main.postDelayed(() -> end("Shared", "Facebook took the video for " + job.page() + ". Look at the Page once."), 1500);
  }

  private void end(String title, String text) {
    main.removeCallbacksAndMessages(null);
    boolean was = running;
    int no = job == null ? 0 : job.no();
    Send done = job;
    ended = SystemClock.uptimeMillis();
    running = false;
    job = null;
    steps = null;
    stage("");
    nodes.clear();
    if (strip != null) {
      getSystemService(WindowManager.class).removeView(strip);
      strip = null;
      stripPause = null;
    }
    getSoftKeyboardController().setShowMode(SHOW_MODE_AUTO);
    Report.line("Result: " + title + ". " + text);
    if (done != null && done.test()) pilot().checked(done, title.equals("Shared") ? "" : title.equals("Not posted") ? "Another Page is open in this Facebook, not " + done.page() : text);
    else pilot().finished(no, title.equals("Shared") ? "shared" : title.startsWith("Look at") ? "look" : title.equals("Not posted") ? "held" : title.equals("Signed out") ? "login" : "failed", text);
    clocks.postDelayed(() -> pilot().tick(), 4000);
    if (was) startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    if (done == null) return;
    clocks.postDelayed(
        () -> {
          // Taken away like with a swipe. A Studio closes itself.
          if (!done.studio()) Door.shut(this);
          if (job == null) hush(false);
        },
        1200);
    // What is left of it in the memory goes later, by itself, when the upload is long through.
    clocks.postDelayed(
        () -> {
          if (job == null || !job.app().equals(done.app())) getSystemService(ActivityManager.class).killBackgroundProcesses(done.app());
        },
        6 * 60_000L);
  }

  // ------------------------------------------------------------- the screen

  private List<Steps.Item> read() {
    nodes.clear();
    List<Steps.Item> out = new ArrayList<>();
    for (AccessibilityWindowInfo w : getWindows()) {
      AccessibilityNodeInfo r = w.getRoot();
      if (r != null && job.app().contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) walk(r, out, 0);
    }
    return out;
  }

  private void walk(AccessibilityNodeInfo n, List<Steps.Item> out, int deep) {
    if (n == null || deep > 60 || out.size() > 1500) return;
    if (n.isVisibleToUser()) {
      String hint = text(n.getHintText());
      // An empty box shows its hint as if it were text.
      String text = n.isShowingHintText() ? "" : text(n.getText());
      String desc = text(n.getContentDescription());
      if (!text.isEmpty() || !desc.isEmpty() || !hint.isEmpty() || n.isEditable() || n.isCheckable()) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        out.add(new Steps.Item(text, desc, hint, n.isEnabled(), n.isEditable(), n.isCheckable() && n.isChecked(), r.top, r.bottom));
        nodes.add(n);
      }
    }
    for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), out, deep + 1);
  }

  private static String text(CharSequence s) {
    return s == null ? "" : s.toString();
  }

  private static String names(List<Steps.Item> all) {
    StringBuilder b = new StringBuilder();
    for (Steps.Item i : all) b.append(i.text()).append('|').append(i.desc()).append('|').append(i.enabled()).append('\n');
    return b.toString();
  }

  private void picture(String name) {
    takeScreenshot(
        Display.DEFAULT_DISPLAY,
        getMainExecutor(),
        new TakeScreenshotCallback() {
          @Override
          public void onSuccess(ScreenshotResult s) {
            Bitmap b = Bitmap.wrapHardwareBuffer(s.getHardwareBuffer(), s.getColorSpace());
            if (b != null) Report.picture(Poster.this, name, b);
            s.getHardwareBuffer().close();
          }

          @Override
          public void onFailure(int code) {
            Report.line("No picture, " + code);
          }
        });
  }

  /** A small strip on top: says what happens, holds Stop, and keeps the screen on. */
  private void strip() {
    strip = new LinearLayout(this);
    strip.setGravity(Gravity.CENTER_VERTICAL);
    float d = getResources().getDisplayMetrics().density;
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Color.parseColor("#14162A"));
    bg.setCornerRadius(18 * d);
    strip.setBackground(bg);
    strip.setPadding((int) (16 * d), 0, (int) (4 * d), 0);
    stripText = new TextView(this);
    stripText.setTextColor(Color.WHITE);
    stripText.setTextSize(14);
    strip.addView(stripText, new LinearLayout.LayoutParams(0, -2, 1));
    stripPause = new Button(this, null, android.R.attr.borderlessButtonStyle);
    stripPause.setText(paused ? "Resume" : "Pause");
    stripPause.setAllCaps(false);
    stripPause.setTextColor(Color.WHITE);
    stripPause.setOnClickListener(v -> pause(!paused));
    strip.addView(stripPause);
    Button stop = new Button(this, null, android.R.attr.borderlessButtonStyle);
    stop.setText("Stop");
    stop.setAllCaps(false);
    stop.setTextColor(Color.parseColor("#FFB4B4"));
    stop.setOnClickListener(
        v -> stop());
    strip.addView(stop);
    WindowManager.LayoutParams p =
        new WindowManager.LayoutParams(
            -1,
            (int) (52 * d),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT);
    // Low on the page, above Facebook's own buttons, where nothing is pressed.
    p.gravity = Gravity.BOTTOM;
    p.y = (int) (150 * d);
    p.horizontalMargin = 0.03f;
    getSystemService(WindowManager.class).addView(strip, p);
  }

  private void say(String s) {
    if (s.equals(said) && !s.equals("Opening Facebook")) return;
    said = s;
    if (stripText != null) stripText.setText(s);
    Report.line("Step: " + s);
    if (job != null) pilot().say(job.no(), s);
    Log.i("MultiFacePost", "step " + s);
  }
}
