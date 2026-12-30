package com.naimat.multiface.save;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.MediaSession;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;

/** Puts one video on one site, inside the room of its office, on a screen that nobody sees. */
final class Worker {
  interface Ear {
    void at(Worker w, String state, String text);
  }

  static final Pattern CHANNEL = Pattern.compile("studio\\.youtube\\.com/channel/(UC[\\w-]+)");
  private static final long SILENT = 12 * 60_000;
  final int no;
  final String office;
  final String to;
  private final Bundle order;
  private final Rooms rooms;
  private final Ear ear;
  private final Handler main = new Handler(Looper.getMainLooper());
  private GeckoSession session;
  private Stage stage;
  private WebExtension.Port port;
  private File folder;
  private final List<File> files = new ArrayList<>();
  private final boolean pictures;
  private boolean given;
  /** The last button was pressed: from now on it counts as posted until somebody says no. */
  private boolean pressed;
  private boolean over;
  /** A person does the rest on the glass. */
  private boolean taken;
  private long touched;
  private String url = "";

  Worker(Rooms rooms, Bundle order, Ear ear) {
    this.rooms = rooms;
    this.order = order;
    this.ear = ear;
    no = order.getInt("no");
    office = order.getString("office");
    to = order.getString("to");
    pictures = order.getBoolean("pictures");
  }

  void start() {
    say("step", "Checking its internet");
    rooms.net.execute(
        () -> {
          boolean ok = ready();
          main.post(
              () -> {
                if (over) return;
                if (!ok) end("failed", "The video could not be read");
                else rooms.prove(office, wrong -> {
                  if (over) return;
                  if (wrong.isEmpty()) open();
                  else end("proxy", wrong);
                });
              });
        });
  }

  /** The site sees a file that is called video.mp4, or photo1.jpg and so on, and nothing else. */
  private boolean ready() {
    folder = new File(rooms.app.getCacheDir(), "web/" + no + "-" + to);
    clean(folder);
    folder.mkdirs();
    String[] all = order.getStringArray("files");
    for (int i = 0; all != null && i < all.length; i++) {
      String end = all[i].replaceFirst(".*\\.", "");
      File f = new File(folder, !pictures ? "video.mp4" : (end.equals("mp4") ? "clip" : "photo") + (i + 1) + "." + (end.matches("mp4|png|webp") ? end : "jpg"));
      if (!ready(Uri.parse(all[i]), f)) return false;
      files.add(f);
    }
    return !files.isEmpty();
  }

  private boolean ready(Uri from, File video) {
    Context c = rooms.app;
    if (Files.ours(from.toString())) {
      File f = Files.file(c, from);
      if (!f.exists()) return false;
      try {
        Os.symlink(f.getPath(), video.getPath());
        return true;
      } catch (ErrnoException e) {
        Log.w("Office", "link", e);
      }
    }
    try (InputStream in = c.getContentResolver().openInputStream(from); FileOutputStream out = new FileOutputStream(video)) {
      Gallery.copy(in, out);
      return video.length() > 0;
    } catch (IOException | RuntimeException e) {
      return false;
    }
  }

  private static void clean(File f) {
    File[] all = f.listFiles();
    if (all != null) for (File x : all) x.delete();
    f.delete();
  }

  private String channel() {
    return rooms.app.getSharedPreferences("web", 0).getString("channel" + office, "");
  }

  private final Stage.Owner owner =
      new Stage.Owner() {
        @Override
        public void take() {
          if (over || taken) return;
          taken = true;
          stage.taken = true;
          main.removeCallbacksAndMessages(null);
          main.postDelayed(this::done, 40 * 60_000);
          try {
            post(new JSONObject().put("stop", true));
          } catch (JSONException e) {
            Log.w("Office", "take", e);
          }
          say("step", "You have it now");
        }

        @Override
        public void done() {
          // Nobody but the site knows what the person did: its list is asked afterwards.
          if (given || pressed) end("look", "You finished it yourself");
          else end("stopped", "");
        }

        @Override
        public void stop() {
          Worker.this.stop();
        }
      };

  private void open() {
    say("step", "Opening " + Sites.NAME.get(to));
    session = rooms.session(office);
    session.setNavigationDelegate(new Way());
    session.setPromptDelegate(new Prompts());
    session.setContentDelegate(
        new GeckoSession.ContentDelegate() {
          @Override
          public void onCrash(GeckoSession s) {
            gone();
          }

          @Override
          public void onKill(GeckoSession s) {
            gone();
          }
        });
    session.setMediaSessionDelegate(
        new MediaSession.Delegate() {
          @Override
          public void onActivated(GeckoSession s, MediaSession m) {
            m.muteAudio(true);
          }
        });
    session.getWebExtensionController().setMessageDelegate(rooms.extension, new Hand(), "site");
    session.open(rooms.runtime);
    stage = new Stage(session, office, to, true, "Opening " + Sites.NAME.get(to), owner);
    session.setActive(true);
    session.setFocused(true);
    rooms.ask("mute", x -> {}, Rooms.jar(office));
    String test = rooms.rooms.get(office).test;
    if (!test.isEmpty()) session.loadUri(test + (to.equals("yt") ? "/yt" : pictures ? "/me/" : Sites.upload(to)));
    else if (to.equals("yt")) session.loadUri(channel().isEmpty() ? Sites.door(to) : Sites.base(to) + "/channel/" + channel() + Sites.upload(to));
    else session.loadUri(Sites.base(to) + (pictures ? "/me/" : Sites.upload(to)));
    beat();
  }

  private final Runnable silent = this::silent;

  private void silent() {
    if (pressed) end("look", "The last button was pressed, then the page said nothing more");
    else end("failed", given ? "The page said nothing more" : Sites.NAME.get(to) + " did not take " + (pictures ? "the pictures" : "the video"));
  }

  private void beat() {
    if (taken) return;
    main.removeCallbacks(silent);
    main.postDelayed(silent, given ? SILENT : 5 * 60_000);
  }

  private final Runnable out = this::out;

  private void out() {
    end("login", Sites.NAME.get(to) + " is signed out");
  }

  private void gone() {
    end(pressed ? "look" : "failed", pressed ? "The last button was pressed, then the page closed" : "The phone needed the memory and closed the page");
  }

  void stop() {
    end("stopped", "");
  }

  private void say(String state, String text) {
    if (stage != null && state.matches("step|publish")) stage.say(text);
    ear.at(this, state, text);
  }

  private void end(String state, String text) {
    if (over) return;
    over = true;
    main.removeCallbacksAndMessages(null);
    if (session != null) {
      if (stage != null) stage.close();
      session.close();
    }
    rooms.net.execute(() -> clean(folder));
    say(state, text);
  }

  private void post(JSONObject o) {
    if (port != null) port.postMessage(o);
  }

  // ------------------------------------------------------------- the page

  private final class Hand implements WebExtension.MessageDelegate, WebExtension.PortDelegate {
    @Override
    public void onConnect(WebExtension.Port p) {
      if (over) return;
      port = p;
      p.setDelegate(this);
      if (taken) return;
      main.removeCallbacks(out);
      if (pressed) {
        // The site went on to its list of posts by itself.
        boolean there = !pictures && (to.equals("tt") ? url.contains("/tiktokstudio/content") : to.equals("fb") && !url.contains("/reels/create"));
        if (there) end("shared", "Posted on " + Sites.NAME.get(to));
        else end("look", "The last button was pressed, then the page opened anew");
        return;
      }
      if (given) {
        end("failed", "The page opened anew during the upload");
        return;
      }
      if (to.equals("yt") && !url.contains("d=ud") && !channel().isEmpty() && rooms.rooms.get(office).test.isEmpty()) return;
      try {
        post(new JSONObject().put("look", true));
      } catch (JSONException e) {
        Log.w("Office", "look", e);
      }
    }

    @Override
    public void onPortMessage(Object m, WebExtension.Port p) {
      if (over || p != port || !(m instanceof JSONObject o)) return;
      beat();
      if (o.has("x")) {
        if (taken) return;
        press((float) o.optDouble("x"), (float) o.optDouble("y"));
        return;
      }
      if (o.has("link") || o.has("note")) {
        say(o.has("link") ? "link" : "note", o.optString(o.has("link") ? "link" : "note"));
        return;
      }
      if (taken) return;
      String state = o.optString("state");
      if (state.isEmpty()) return;
      if (state.equals("publish")) pressed = true;
      if (state.matches("step|publish")) say(state, o.optString("text"));
      else if (pressed && state.matches("failed|held|login|check")) end("look", o.optString("text"));
      else end(state, o.optString("text"));
    }

    @Override
    public void onDisconnect(WebExtension.Port p) {
      if (p == port) port = null;
    }
  }

  private void press(float x, float y) {
    long now = SystemClock.uptimeMillis();
    if (now - touched < 1500 || x < 0 || y < 0 || x > stage.wide() || y > stage.high()) return;
    touched = now;
    touch(now, MotionEvent.ACTION_DOWN, x, y);
    main.postDelayed(() -> { if (!over) touch(now, MotionEvent.ACTION_UP, x, y); }, 80);
  }

  private void touch(long from, int what, float x, float y) {
    MotionEvent e = MotionEvent.obtain(from, SystemClock.uptimeMillis(), what, x, y, 0);
    e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    session.getPanZoomController().onTouchEvent(e);
    e.recycle();
  }

  private final class Way implements GeckoSession.NavigationDelegate {
    @Override
    public void onLocationChange(GeckoSession s, String u, List<GeckoSession.PermissionDelegate.ContentPermission> p, Boolean gesture) {
      if (u == null || over) return;
      url = u;
      if (taken) return;
      main.removeCallbacks(out);
      if (Sites.narrow(u)) main.postDelayed(out, 20_000);
      Matcher m = CHANNEL.matcher(u);
      if (!m.find() || given || pressed) return;
      rooms.app.getSharedPreferences("web", 0).edit().putString("channel" + office, m.group(1)).apply();
      if (!u.contains("d=ud")) main.post(() -> { if (!over && !given) s.loadUri(Sites.base(to) + "/channel/" + m.group(1) + Sites.upload(to)); });
    }

    @Override
    public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String u) {
      return null;
    }

    @Override
    public GeckoResult<String> onLoadError(GeckoSession s, String u, WebRequestError e) {
      Log.w("Office", "not opened " + office + " " + to + " " + e.category + " " + e.code);
      if (e.category == WebRequestError.ERROR_CATEGORY_PROXY) {
        rooms.rooms.get(office).proved = 0;
        end(pressed ? "look" : "proxy", pressed ? "The last button was pressed, then the proxy went away" : "The proxy is down");
      } else end(pressed ? "look" : "net", pressed ? "The last button was pressed, then the internet went away" : "The page did not open");
      return null;
    }
  }

  private final class Prompts implements GeckoSession.PromptDelegate {
    @Override
    public GeckoResult<PromptResponse> onFilePrompt(GeckoSession s, FilePrompt p) {
      if (given || over) return GeckoResult.fromValue(p.dismiss());
      given = true;
      say("step", pictures ? "Handing over the pictures" : "Handing over the video");
      main.postDelayed(
          () -> {
            if (taken) return;
            try {
              post(new JSONObject().put("publish", new JSONObject().put("title", order.getString("title")).put("description", order.getString("caption")).put("caption", order.getString("caption")).put("kids", order.getBoolean("kids")).put("page", order.getString("page"))));
            } catch (JSONException e) {
              Log.w("Office", "publish", e);
            }
          },
          800);
      return GeckoResult.fromValue(files.size() == 1 ? p.confirm(rooms.app, Uri.fromFile(files.get(0))) : p.confirm(rooms.app, files.stream().map(Uri::fromFile).toArray(Uri[]::new)));
    }

    @Override
    public GeckoResult<PromptResponse> onBeforeUnloadPrompt(GeckoSession s, BeforeUnloadPrompt p) {
      return GeckoResult.fromValue(p.confirm(org.mozilla.geckoview.AllowOrDeny.ALLOW));
    }
  }
}
