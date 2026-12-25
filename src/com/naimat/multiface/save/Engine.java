package com.naimat.multiface.save;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * The work, one post at a time: open its page, read it, download, clean, put
 * it in the Gallery, then ask Groq for titles. State is touched on the main
 * thread only; downloads and Groq run beside it.
 */
final class Engine {
  /** A site that said no is left alone this long. */
  private static final long PAUSE = 10 * 60 * 1000;

  private static Engine one;

  static Engine get(Context c) {
    if (one == null) one = new Engine(c.getApplicationContext());
    return one;
  }

  /** What the open screen offers the engine: the page it reads posts with. */
  interface Screen {
    void open(String url);

    void ask(String script, Consumer<String> answer);

    boolean isShowingSite();

    void changed();

    /** Only the numbers of the running work moved. */
    void moved();
  }

  static final class Job {
    final int no;
    Links.Post post;
    boolean again;
    /** waiting, opening, confirm, duplicate, login, check, downloading, cleaning, failed */
    String state = "waiting";
    String error = "";
    JSONObject item;
    long started;
    boolean loaded;
    /** Live numbers of the download. */
    volatile int file;
    volatile int fileCount = 1;
    volatile long done;
    volatile long total;
    volatile long speed;
    /** Taken off the list; its download stops at the next piece. */
    volatile boolean gone;

    Job(int no, Links.Post post) {
      this.no = no;
      this.post = post;
    }

    float progress() {
      return total <= 0 ? 0 : (file + (float) done / total) / fileCount;
    }
  }

  final Store store;
  final Sends sends;
  /** The browser's own name, as the sites saw it when the post was opened. */
  String agent = "";
  private final Context app;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService files = Executors.newSingleThreadExecutor();
  private final ExecutorService writer = Executors.newSingleThreadExecutor();
  final List<Job> jobs = new ArrayList<>();
  private final List<String> writing = new ArrayList<>();
  private Job current;
  private Screen screen;
  private String script;
  private int count;

  private Engine(Context app) {
    this.app = app;
    store = new Store(app);
    sends = new Sends(this);
    File[] old = work().listFiles();
    if (old != null) for (File f : old) f.delete();
  }

  private File work() {
    File d = new File(app.getCacheDir(), "work");
    d.mkdirs();
    return d;
  }

  File thumbs() {
    File d = new File(app.getFilesDir(), "thumbs");
    d.mkdirs();
    return d;
  }

  void attach(Screen s) {
    screen = s;
    next();
  }

  void detach(Screen s) {
    if (screen != s) return;
    screen = null;
    // Its page went with it; the post is opened again with the next screen.
    if (current != null && current.state.equals("opening")) {
      current.state = "waiting";
      current = null;
    }
  }

  // ------------------------------------------------------------ the list

  /** Takes every post link out of `text`; says how many there were. */
  int add(String text) {
    List<Links.Post> posts = Links.find(text);
    for (Links.Post p : posts) {
      boolean here = false;
      for (Job j : jobs) {
        here |= j.post.url().equals(p.url()) || !p.id().isEmpty() && j.post.id().equals(p.id());
      }
      if (here) continue;
      Job j = new Job(++count, p);
      if (store.savedAt(p.id()) > 0) j.state = "duplicate";
      jobs.add(j);
    }
    next();
    return posts.size();
  }

  private Job job(int no) {
    for (Job j : jobs) if (j.no == no) return j;
    return null;
  }

  void drop(int no) {
    Job j = job(no);
    if (j == null) return;
    j.gone = true;
    jobs.remove(j);
    if (j == current) current = null;
    next();
  }

  /** Once more; for a post saved before, this is "download again". */
  void retry(int no) {
    Job j = job(no);
    if (j == null || j == current) return;
    if (j.state.equals("duplicate")) j.again = true;
    j.error = "";
    j.state = "waiting";
    next();
  }

  /** The answer to "is this your office's own account?". */
  void confirm(int no, boolean yes) {
    Job j = job(no);
    if (j == null || j.item == null) return;
    if (!yes) {
      drop(no);
      return;
    }
    String account = account(j);
    if (!store.hasAccount(account)) store.edit(d -> Store.list(d, "accounts").put(account));
    // Everything else waiting for the same answer goes on too.
    for (Job other : jobs) {
      if (other.state.equals("confirm") && account(other).equals(account)) other.state = "waiting";
    }
    next();
  }

  private static String account(Job j) {
    return j.post.site() + ":" + j.item.optString("user");
  }

  static boolean signedIn(String site) {
    String c = CookieManager.getInstance().getCookie(Net.base(site));
    if (c == null) return false;
    return (" " + c).contains(site.equals(Links.TT) ? " sessionid=" : " ds_user_id=");
  }

  /** After a sign-in: posts that waited for it go on, and the site's rest is over. */
  void siteReady(String site) {
    store.edit(d -> Store.map(d, "pause").remove(site));
    for (Job j : jobs) {
      boolean waits = j.state.equals("login") || j.state.equals("check");
      if (waits && j.post.site().equals(site)) j.state = "waiting";
    }
    next();
  }

  void next() {
    main.post(this::step);
  }

  private void step() {
    if (current == null) {
      for (Job j : jobs) {
        if (!j.state.equals("waiting")) continue;
        if (j.item == null && (screen == null || screen.isShowingSite())) continue;
        current = j;
        break;
      }
      if (current != null) {
        if (current.item != null) take(current);
        else open(current);
      }
    }
    WorkService.show(app, current != null);
    changed();
  }

  void changed() {
    if (screen != null) screen.changed();
  }

  private void finish(Job j, String state, String error) {
    j.state = state;
    j.error = error;
    if (current == j) current = null;
    next();
  }

  // -------------------------------------------------------- reading a post

  private void open(Job j) {
    String site = j.post.site();
    long left = store.pausedUntil(site) - System.currentTimeMillis();
    if (left > 0) {
      finish(j, "failed", "pause:" + (left / 60000 + 1));
      return;
    }
    j.state = "opening";
    j.started = System.currentTimeMillis();
    j.loaded = false;
    String url = j.post.url();
    if (Net.check) {
      url = url.replaceFirst("^https://(\\w+)\\.(instagram|tiktok)\\.com", Net.base(site));
    }
    screen.open(url);
    main.postDelayed(() -> look(j), 900);
  }

  void pageLoaded() {
    if (current != null) current.loaded = true;
  }

  private void look(Job j) {
    if (current != j || !j.state.equals("opening") || screen == null) return;
    String site = j.post.site();
    if (System.currentTimeMillis() - j.started > 75000) {
      finish(j, "failed", "slow");
      return;
    }
    String run =
        script()
            .replace("$SITE", site)
            .replace("$SIGNED", String.valueOf(signedIn(site)))
            .replace("$READY", String.valueOf(j.loaded));
    screen.ask(run, raw -> answer(j, raw));
  }

  private void answer(Job j, String raw) {
    if (current != j || !j.state.equals("opening")) return;
    JSONObject v = null;
    try {
      Object text = new JSONTokener(raw == null ? "null" : raw).nextValue();
      if (text instanceof String) v = new JSONObject((String) text);
    } catch (JSONException e) {
      // The page is between two addresses; look again.
    }
    String s = v == null ? "wait" : v.optString("s");
    switch (s) {
      case "item":
        read(j, v);
        break;
      case "login":
      case "check":
        finish(j, s, "");
        break;
      case "gone":
        finish(j, "failed", "gone");
        break;
      case "refused":
        store.edit(
            d -> Store.map(d, "pause").put(j.post.site(), System.currentTimeMillis() + PAUSE));
        finish(j, "failed", "refused");
        break;
      default:
        main.postDelayed(() -> look(j), 700);
    }
  }

  private String script() {
    if (script == null) {
      try (InputStream in = app.getAssets().open("extract.js")) {
        byte[] b = new byte[in.available()];
        int at = 0;
        for (int n; at < b.length && (n = in.read(b, at, b.length - at)) > 0; ) at += n;
        script = new String(b, StandardCharsets.UTF_8);
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    }
    return script;
  }

  private void read(Job j, JSONObject v) {
    j.item = v;
    j.post = new Links.Post(j.post.site(), v.optString("code"), j.post.url());
    JSONArray media = v.optJSONArray("media");
    if (media == null || media.length() == 0 || v.optString("user").isEmpty()) {
      j.item = null;
      finish(j, "failed", "empty");
    } else if (!store.hasAccount(account(j))) {
      finish(j, "confirm", "");
    } else {
      take(j);
    }
  }

  // ------------------------------------------------- download and clean-up

  private void take(Job j) {
    // A short link only now says which post it is.
    if (!j.again && store.savedAt(j.post.id()) > 0) {
      finish(j, "duplicate", "");
      return;
    }
    j.state = "downloading";
    j.done = j.total = j.speed = j.file = 0;
    tick(j);
    files.execute(
        () -> {
          try {
            JSONObject e = bring(j);
            main.post(
                () -> {
                  if (jobs.contains(j)) done(e, j);
                  jobs.remove(j);
                  finish(j, "", "");
                });
          } catch (Net.Refused e) {
            // The address of a file lives a few hours; the post is read anew.
            main.post(
                () -> {
                  j.item = null;
                  finish(j, "failed", "file");
                });
          } catch (Exception e) {
            android.util.Log.w("MultiFaceSave", "post failed", e);
            String why = e instanceof IOException ? String.valueOf(e.getMessage()) : "";
            main.post(() -> finish(j, "failed", "io:" + why));
          }
        });
  }

  /** While it downloads, the screen and the notification get fresh numbers. */
  private void tick(Job j) {
    if (current != j) return;
    WorkService.progress(app, j.progress());
    if (screen != null) screen.moved();
    main.postDelayed(() -> tick(j), 250);
  }

  private JSONObject bring(Job j) throws Exception {
    JSONArray media = j.item.getJSONArray("media");
    JSONArray saved = new JSONArray();
    String id = j.post.id().replaceAll("[^\\w-]", "_") + "_" + System.currentTimeMillis();
    boolean pictured = false;
    boolean anyVideo = false;
    long bytes = 0;
    j.fileCount = media.length();
    File part = new File(work(), "job" + j.no);
    File sound = new File(work(), "job" + j.no + "s");
    File whole = new File(work(), "job" + j.no + "w");
    try {
      for (int i = 0; i < media.length(); i++) {
        JSONObject m = media.getJSONObject(i);
        boolean video = m.getBoolean("video");
        anyVideo |= video;
        j.file = i;
        j.state = "downloading";
        File ready = part;
        fetch(j, m.getString("url"), part, 0);
        if (m.has("ready")) {
          try {
            String audio = m.getString("audio");
            if (!audio.isEmpty()) fetch(j, audio, sound, part.length());
            j.state = "cleaning";
            Joiner.join(part, audio.isEmpty() ? null : sound, whole);
            ready = whole;
          } catch (Exception e) {
            // The two parts would not go together: Instagram's ready-made file.
            android.util.Log.w("MultiFaceSave", "joining failed", e);
            j.state = "downloading";
            fetch(j, m.getString("ready"), part, 0);
          }
        }
        j.state = "cleaning";
        String kind = Gallery.clean(ready, video);
        if (!pictured) pictured = Gallery.thumb(ready, video, new File(thumbs(), id + ".jpg"));
        bytes += ready.length();
        Gallery.Saved s = Gallery.save(app, ready, kind, media.length() > 1 ? i + 1 : 0);
        saved.put(
            new JSONObject()
                .put("uri", s.uri())
                .put("mime", s.mime())
                .put("width", s.width())
                .put("height", s.height())
                .put("posted", m.optJSONArray("posted")));
      }
    } finally {
      part.delete();
      sound.delete();
      whole.delete();
    }
    String caption = j.item.optString("caption");
    String title = Captions.title(caption, 90);
    return new JSONObject()
        .put("id", id)
        .put("post", j.post.id())
        .put("account", j.post.site() + ":" + j.item.optString("user"))
        .put("at", System.currentTimeMillis())
        .put("bytes", bytes)
        .put("media", saved)
        .put("video", anyVideo)
        .put("thumb", pictured)
        .put("caption", caption)
        .put("titles", title.isEmpty() ? new JSONArray() : new JSONArray().put(title))
        .put("description", Captions.description(caption))
        .put("hashtags", new JSONArray(Captions.hashtags(caption)))
        .put("ai", "");
  }

  private void fetch(Job j, String url, File to, long before) throws IOException {
    to.delete();
    long[] mark = {System.currentTimeMillis(), 0};
    Net.download(
        j.post.site(),
        url,
        agent,
        to,
        (done, total) -> {
          if (j.gone) throw new IllegalStateException("stopped");
          long now = System.currentTimeMillis();
          if (now - mark[0] >= 500) {
            long fresh = Math.max(0, done - mark[1]) * 1000 / (now - mark[0]);
            j.speed = j.speed == 0 ? fresh : (j.speed * 2 + fresh) / 3;
            mark[0] = now;
            mark[1] = done;
          }
          j.total = total < 0 ? 0 : before + total;
          j.done = before + done;
        });
  }

  private void done(JSONObject e, Job j) {
    store.edit(
        d -> {
          JSONArray old = Store.list(d, "entries");
          JSONArray list = new JSONArray().put(e);
          for (int i = 0; i < old.length(); i++) list.put(old.get(i));
          d.put("entries", list);
          Store.map(d, "history").put(j.post.id(), e.getLong("at"));
        });
    write(e.optString("id"));
  }

  // --------------------------------------------------------------- titles

  void write(String id) {
    JSONObject e = store.entry(id);
    if (e == null || writing.contains(id)) return;
    writing.add(id);
    changed();
    String caption = e.optString("caption");
    writer.execute(
        () -> {
          JSONObject v = null;
          try {
            v = Net.captions(store.keys(), caption, store.setting("language"), store.setting("style"));
          } catch (Exception x) {
            android.util.Log.w("MultiFaceSave", "titles failed", x);
          }
          JSONObject r = v;
          main.post(() -> written(id, r));
        });
  }

  private void written(String id, JSONObject r) {
    writing.remove(id);
    store.edit(
        d -> {
          JSONObject x = store.entry(id);
          if (x == null) return;
          if (r == null || r.has("error")) {
            x.put("ai", r == null ? "groq" : r.getString("error"));
            return;
          }
          x.put("ai", "ok");
          x.put("titles", r.get("titles"));
          if (!r.getString("description").isEmpty()) x.put("description", r.get("description"));
          if (r.getJSONArray("hashtags").length() > 0) x.put("hashtags", r.get("hashtags"));
        });
    changed();
  }

  /** Tries a Groq key, then keeps it; the answer is "" or what was wrong. */
  void addKey(String name, String key, Consumer<String> answer) {
    writer.execute(
        () -> {
          String error = "";
          try {
            Net.model(key);
            store.addKey(name, key);
          } catch (Net.Refused e) {
            error = e.status == 401 || e.status == 403 ? "badkey" : "groq";
          } catch (Exception e) {
            error = "net";
          }
          String r = error;
          main.post(
              () -> {
                answer.accept(r);
                changed();
              });
        });
  }

  // --------------------------------------------------------------- entries

  void delete(String id, boolean gallery) {
    JSONObject e = store.entry(id);
    if (e == null) return;
    JSONArray media = e.optJSONArray("media");
    for (int i = 0; gallery && media != null && i < media.length(); i++) {
      try {
        Uri at = Uri.parse(media.getJSONObject(i).getString("uri"));
        app.getContentResolver().delete(at, null, null);
      } catch (Exception x) {
        android.util.Log.w("MultiFaceSave", "not deleted", x);
      }
    }
    new File(thumbs(), id + ".jpg").delete();
    store.edit(
        d -> {
          JSONArray list = new JSONArray();
          JSONArray old = Store.list(d, "entries");
          for (int i = 0; i < old.length(); i++) {
            if (!old.getJSONObject(i).optString("id").equals(id)) list.put(old.get(i));
          }
          d.put("entries", list);
        });
    changed();
  }

  Intent view(String id, int n) throws JSONException {
    JSONObject m = store.entry(id).getJSONArray("media").getJSONObject(n);
    return new Intent(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(m.getString("uri")), m.getString("mime"))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  }

  Intent share(String id) throws JSONException {
    JSONObject e = store.entry(id);
    JSONArray media = e.getJSONArray("media");
    ArrayList<Uri> uris = new ArrayList<>();
    for (int i = 0; i < media.length(); i++) {
      uris.add(Uri.parse(media.getJSONObject(i).getString("uri")));
    }
    boolean many = uris.size() > 1;
    Intent i = new Intent(many ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND);
    if (many) i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
    else i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
    String type = !e.optBoolean("video") ? "image/*" : many ? "*/*" : "video/mp4";
    return i.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  }

  /** The posts being worked on, with their live numbers. */
  JSONArray running() throws JSONException {
    JSONArray list = new JSONArray();
    for (Job j : jobs) {
      list.put(
          new JSONObject()
              .put("no", j.no)
              .put("site", j.post.site())
              .put("state", j.state)
              .put("error", j.error)
              .put("progress", j.progress())
              .put("done", j.done)
              .put("total", j.total)
              .put("speed", j.speed)
              .put("file", j.file + 1)
              .put("files", j.fileCount)
              .put("user", j.item == null ? "" : j.item.optString("user"))
              .put("savedAt", store.savedAt(j.post.id())));
    }
    return list;
  }

  /** All the page needs to draw itself; the sealed keys stay out. */
  JSONObject view() {
    JSONObject d = store.copy();
    JSONObject v = new JSONObject();
    try {
      v.put("jobs", running());
      JSONArray entries = Store.list(d, "entries");
      for (int i = 0; i < entries.length(); i++) {
        JSONObject e = entries.getJSONObject(i);
        e.put("writing", writing.contains(e.optString("id")));
      }
      v.put("entries", entries);
      v.put("accounts", Store.list(d, "accounts"));
      JSONArray keys = Store.list(d, "keys");
      for (int i = 0; i < keys.length(); i++) keys.getJSONObject(i).remove("sealed");
      v.put("keys", keys);
      v.put("settings", Store.map(d, "settings"));
      v.put("offices", Store.list(d, "offices"));
      v.put("sends", Store.list(d, "sends"));
      v.put("plan", sends.plan(d));
      v.put("helper", Poster.me != null);
      v.put("paused", app.getSharedPreferences("auto", 0).getBoolean("paused", false));
      v.put(
          "signed",
          new JSONObject().put(Links.IG, signedIn(Links.IG)).put(Links.TT, signedIn(Links.TT)));
    } catch (JSONException e) {
      android.util.Log.w("MultiFaceSave", "view", e);
    }
    return v;
  }
}
