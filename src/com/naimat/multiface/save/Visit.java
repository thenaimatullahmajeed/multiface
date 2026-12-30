package com.naimat.multiface.save;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.regex.Matcher;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.MediaSession;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;

/**
 * Looks something up in the room of an office, on a screen that nobody sees: the
 * list of its posts, its comments, a folder that a client shares; or sends the
 * answer that a member wrote. The pages of an errand are read one after the other.
 */
final class Visit {
  interface Ear {
    void at(Visit v, JSONObject answer);

    /** One of several answers is through. */
    void one(Visit v, JSONObject answer);
  }

  final int no;
  final String office;
  private final String to;
  private final String kind;
  private final JSONObject data;
  private final Rooms rooms;
  private final Ear ear;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final JSONArray pages;
  private int at;
  private GeckoSession session;
  private Stage stage;
  private WebExtension.Port port;
  private boolean over;
  /** The Send button was pressed: nothing is pressed a second time. */
  private boolean pressed;
  private long touched;
  private JSONObject first;

  Visit(Rooms rooms, Bundle b, Ear ear) throws JSONException {
    this.rooms = rooms;
    this.ear = ear;
    no = b.getInt("no");
    office = b.getString("office");
    to = b.getString("to");
    kind = b.getString("kind");
    data = new JSONObject(b.getString("text"));
    pages = data.getJSONArray("pages");
  }

  void start() {
    rooms.prove(
        office,
        wrong -> {
          if (over) return;
          if (wrong.isEmpty()) open();
          else end("proxy", wrong);
        });
  }

  private boolean test() {
    return !rooms.rooms.get(office).test.isEmpty();
  }

  private String channel() {
    return rooms.app.getSharedPreferences("web", 0).getString("channel" + office, "");
  }

  private void open() {
    session = rooms.session(office);
    session.setNavigationDelegate(new Way());
    session.setPromptDelegate(
        new GeckoSession.PromptDelegate() {
          @Override
          public GeckoResult<PromptResponse> onBeforeUnloadPrompt(GeckoSession s, BeforeUnloadPrompt p) {
            return GeckoResult.fromValue(p.confirm(AllowOrDeny.ALLOW));
          }
        });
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

          @Override
          public void onExternalResponse(GeckoSession s, WebResponse r) {
            take(r);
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
    stage = new Stage(session, office, to, false, switch (kind) {
      case "posts" -> "looking whether the post is there";
      case "talk" -> "reading the comments";
      case "reply" -> "sending the answers";
      case "heart" -> "giving hearts";
      case "twin" -> "looking on YouTube for the same video";
      default -> "fetching new files";
    }, new Stage.Owner() {
      @Override
      public void take() {}

      @Override
      public void done() {}

      @Override
      public void stop() {}
    });
    session.setActive(true);
    session.setFocused(true);
    rooms.ask("mute", x -> {}, Rooms.jar(office));
    next();
  }

  private void next() {
    String path = pages.optString(at);
    main.removeCallbacks(late);
    main.postDelayed(late, kind.equals("file") ? 15 * 60_000 : kind.equals("list") ? 4 * 60_000 : 100_000);
    if (path.startsWith("https://")) session.loadUri(test() ? rooms.rooms.get(office).test + path.replaceFirst("https://[^/]+", "") : path);
    else if (!to.equals("yt") || test()) session.loadUri(rooms.base(office, to) + path);
    else session.loadUri(channel().isEmpty() ? Sites.door(to) : Sites.base(to) + "/channel/" + channel() + path);
  }

  private final Runnable late = this::late;

  private void late() {
    end(pressed ? "look" : "failed", "The page took too long");
  }
  private final Runnable out = this::out;

  private void out() {
    end("login", (to.equals("drive") ? "Google" : Sites.NAME.get(to)) + " is signed out");
  }

  private void gone() {
    end(pressed ? "look" : "failed", "The page closed");
  }

  void end(String state, String text) {
    try {
      end(new JSONObject().put("state", state).put("text", text));
    } catch (JSONException e) {
      // Plain words always go in.
    }
  }

  private void end(JSONObject answer) {
    if (over) return;
    over = true;
    main.removeCallbacksAndMessages(null);
    if (session != null) {
      if (stage != null) stage.close();
      session.close();
    }
    ear.at(this, answer);
  }

  // ------------------------------------------------------------- the page

  private final class Hand implements WebExtension.MessageDelegate, WebExtension.PortDelegate {
    @Override
    public void onConnect(WebExtension.Port p) {
      if (over) return;
      port = p;
      p.setDelegate(this);
      main.removeCallbacks(out);
      if (pressed) {
        end("look", "Send was pressed, then the page opened anew");
        return;
      }
      try {
        JSONObject job = new JSONObject(data.toString()).put("kind", kind);
        job.remove("pages");
        p.postMessage(new JSONObject().put("visit", job));
      } catch (JSONException e) {
        Log.w("Office", "visit", e);
      }
    }

    @Override
    public void onPortMessage(Object m, WebExtension.Port p) {
      if (over || p != port || !(m instanceof JSONObject o)) return;
      if (o.has("x")) {
        press((float) o.optDouble("x"), (float) o.optDouble("y"));
        return;
      }
      JSONObject one = o.optJSONObject("one");
      if (one != null) {
        pressed = false;
        main.removeCallbacks(late);
        main.postDelayed(late, 100_000);
        ear.one(Visit.this, one);
        return;
      }
      JSONObject done = o.optJSONObject("done");
      if (done != null) {
        answered(done);
        return;
      }
      String state = o.optString("state");
      if (state.equals("publish")) pressed = true;
      else if (state.matches("login|check|failed|held")) end(pressed ? "look" : state, o.optString("text"));
    }

    @Override
    public void onDisconnect(WebExtension.Port p) {
      if (p == port) port = null;
    }
  }

  /** A post that was not on the first page may stand on the second one. */
  private void answered(JSONObject done) {
    try {
      if (first != null) done.put("n", done.optInt("n") + first.optInt("n"));
      if (kind.matches("posts|twin") && done.optString("link").isEmpty() && at + 1 < pages.length()) {
        first = done;
        at++;
        port = null;
        next();
        return;
      }
      end(done.put("state", "ok"));
    } catch (JSONException e) {
      end("failed", "No answer");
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

  /** A file of the shared folder comes in, through the internet of its office. */
  private void take(WebResponse r) {
    if (over || !kind.equals("file") || r.body == null) return;
    File f = new File(data.optString("file"));
    rooms.net.execute(
        () -> {
          boolean ok;
          try (InputStream in = r.body; FileOutputStream o = new FileOutputStream(f)) {
            Gallery.copy(in, o);
            ok = f.length() > 0;
          } catch (IOException | RuntimeException e) {
            Log.w("Office", "file", e);
            ok = false;
          }
          boolean got = ok;
          main.post(() -> end(got ? "ok" : "failed", got ? "" : "The file did not come"));
        });
  }

  private final class Way implements GeckoSession.NavigationDelegate {
    @Override
    public void onLocationChange(GeckoSession s, String u, List<GeckoSession.PermissionDelegate.ContentPermission> p, Boolean gesture) {
      if (u == null || over) return;
      main.removeCallbacks(out);
      if (Sites.narrow(u)) main.postDelayed(out, 15_000);
      if (!to.equals("yt")) return;
      Matcher m = Worker.CHANNEL.matcher(u);
      if (!m.find()) return;
      boolean fresh = channel().isEmpty();
      rooms.app.getSharedPreferences("web", 0).edit().putString("channel" + office, m.group(1)).apply();
      if (fresh) main.post(() -> { if (!over) next(); });
    }

    @Override
    public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String u) {
      return null;
    }

    @Override
    public GeckoResult<String> onLoadError(GeckoSession s, String u, WebRequestError e) {
      if (kind.equals("file") && e.category == WebRequestError.ERROR_CATEGORY_UNKNOWN) return null;
      if (e.category == WebRequestError.ERROR_CATEGORY_PROXY) {
        rooms.rooms.get(office).proved = 0;
        end(pressed ? "look" : "proxy", "The proxy is down");
      } else end(pressed ? "look" : "net", "The page did not open");
      return null;
    }
  }
}
