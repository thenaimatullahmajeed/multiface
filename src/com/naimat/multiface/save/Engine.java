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

  /** The page that posts and profiles are read with: behind everything with the helper, else the screen's own. */
  interface Page {
    /** Which testing account the next page is read with. */
    default void as(String tester) {}

    void open(String url);

    void ask(String script, Consumer<String> answer);

    /** Nothing more to read for now. */
    void rest();
  }

  interface Screen extends Page {
    boolean isShowingSite();

    /** The app is what the person sees now. */
    boolean front();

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
    /** The testing account it is read with. */
    String tester = "";
    /** The office's account this one is fetched for without a hand; "" when a member asked for it. */
    String source = "";
    /** The post it was started for. */
    String want = "";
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
  final Pilot pilot;
  final Feed feed;
  final Testers testers;
  final Drive drive = new Drive(this);
  /** The browser's own name, as the sites saw it when the post was opened. */
  String agent = "";
  final Context app;
  private final Handler main = new Handler(Looper.getMainLooper());
  /** So many videos come in at the same time; their pages are opened one after the other. */
  static final int LOADS = 3;
  private final ExecutorService files = Executors.newFixedThreadPool(LOADS);
  private int loading;
  private final ExecutorService writer = Executors.newSingleThreadExecutor();
  final List<Job> jobs = new ArrayList<>();
  private final List<String> writing = new ArrayList<>();
  private Job current;
  private Screen screen;
  private Reader reader;
  private String script;
  private int count;
  /** Files from the phone that are being cleaned. */
  private int waiting;

  private Engine(Context app) {
    this.app = app;
    store = new Store(app);
    testers = new Testers(store);
    feed = new Feed(this, app);
    pilot = new Pilot(this, app);
    reader = new Reader(app, this);
    File[] old = work().listFiles();
    if (old != null) for (File f : old) f.delete();
    // Titles that were being written when the app ended.
    main.postDelayed(
        () -> {
          for (JSONObject e : pilot.entries()) if (e.optString("ai").isEmpty()) write(e.optString("id"));
        },
        4000);
  }

  File work() {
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
    if (reader == null) lost();
  }

  /** The page went away; the post is opened again with the next one. */
  private void lost() {
    if (current != null && current.state.equals("opening")) {
      current.state = "waiting";
      current = null;
    }
  }

  Page page() {
    return reader != null ? reader : screen;
  }


  /** A member signs in right now: the site is not opened a second time meanwhile. */
  boolean showingSite() {
    return screen != null && screen.isShowingSite();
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

  /** Fetches one video of an office for its backup. */
  void bring(String source, String post, String url) {
    Job j = new Job(++count, new Links.Post(source.substring(0, source.indexOf(':')), post.substring(post.indexOf(':') + 1), url));
    j.source = source;
    j.want = post;
    jobs.add(j);
    next();
  }

  /** This post is on the list already. */
  boolean coming(String post) {
    if (drive.coming(post)) return true;
    for (Job j : jobs) if (j.post.id().equals(post) || !j.source.isEmpty() && post.equals(j.want)) return true;
    return false;
  }

  /** The page is in use, or a file is on its way. */
  boolean busy() {
    return current != null || loading > 0 || feed.reading() || drive.busy();
  }

  /** Room for one more video beside those that come in already. */
  boolean open() {
    return current == null && loading < LOADS && !feed.reading();
  }

  Screen screen() {
    return screen;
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
    return signedIn(site, "");
  }

  /** The site's own mark of a sign-in, of one testing account. */
  static boolean signedIn(String site, String tester) {
    String c = Testers.cookies(tester).getCookie(Net.base(site));
    if (c == null) return false;
    return (" " + c).contains(site.equals(Links.TT) ? " sessionid=" : " ds_user_id=");
  }

  /** After a sign-in: posts that waited for it go on, and the site's rest is over. */
  void siteReady(String site, String tester) {
    String k = Testers.key(site, tester);
    store.edit(
        d -> {
          Store.map(d, "pause").remove(k);
          Store.map(d, "refusals").remove(k);
          if (signedIn(site, tester)) Store.map(d, "stopped").remove(k);
        });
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
    if (open()) {
      for (Job j : jobs) {
        if (!j.state.equals("waiting")) continue;
        if (j.item == null && (page() == null || showingSite())) continue;
        current = j;
        break;
      }
      if (current != null) {
        if (current.item != null) take(current);
        else open(current);
      }
    }
    WorkService.show(app);
    changed();
  }

  void changed() {
    if (screen != null) screen.changed();
  }

  private void finish(Job j, String state, String error) {
    if (!j.source.isEmpty() && !state.isEmpty()) {
      // Nobody waits for this one: it goes off the list, and the feed remembers why.
      jobs.remove(j);
      feed.failed(j.source, j.tester, j.post.id(), state, error);
    }
    j.state = state;
    j.error = error;
    if (current == j) current = null;
    if (page() != null) page().rest();
    next();
  }

  // -------------------------------------------------------- reading a post

  private void open(Job j) {
    String site = j.post.site();
    j.tester = j.source.isEmpty() ? testers.any(site) : testers.reader(j.source);
    long left = store.pausedUntil(Testers.key(site, j.tester)) - System.currentTimeMillis();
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
    page().as(j.tester);
    page().open(url);
    main.postDelayed(() -> look(j), 900);
  }

  void pageLoaded(Page from) {
    if (from != page()) return;
    if (current != null) current.loaded = true;
    feed.loaded();
  }

  private void look(Job j) {
    if (current != j || !j.state.equals("opening") || page() == null) return;
    String site = j.post.site();
    if (System.currentTimeMillis() - j.started > 75000) {
      finish(j, "failed", "slow");
      return;
    }
    String run =
        script()
            .replace("$SITE", site)
            .replace("$SIGNED", String.valueOf(signedIn(site, j.tester)))
            .replace("$READY", String.valueOf(j.loaded));
    page().ask(run, raw -> answer(j, raw));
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
    // The sign-in page from before may still stand here for a moment.
    if (s.matches("login|check") && !j.loaded && System.currentTimeMillis() - j.started < 8000) s = "wait";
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
        rest(Testers.key(j.post.site(), j.tester));
        finish(j, "failed", "refused");
        break;
      default:
        main.postDelayed(() -> look(j), 700);
    }
  }

  /** A site that says no is left alone, each time longer: 10 minutes, 1 hour, 6 hours, a day. */
  void rest(String site) {
    store.edit(
        d -> {
          int n = Store.map(d, "refusals").optInt(site);
          Store.map(d, "refusals").put(site, n + 1);
          Store.map(d, "pause").put(site, System.currentTimeMillis() + PAUSE * new int[] {1, 6, 36, 144}[Math.min(n, 3)]);
        });
    store.flush();
  }

  private String script() {
    if (script == null) script = asset("extract.js");
    return script;
  }

  /** Android 12 has no readAllBytes. */
  static String text(InputStream in) throws IOException {
    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
    Gallery.copy(in, o);
    return new String(o.toByteArray(), StandardCharsets.UTF_8);
  }

  String asset(String name) {
    try (InputStream in = app.getAssets().open(name)) {
      return text(in);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private void read(Job j, JSONObject v) {
    j.item = v;
    j.post = new Links.Post(j.post.site(), v.optString("code"), j.post.url());
    JSONArray media = v.optJSONArray("media");
    if (media == null || media.length() == 0 || v.optString("user").isEmpty()) {
      j.item = null;
      finish(j, "failed", "empty");
    } else if (!j.source.isEmpty() && (media.length() != 1 || !media.optJSONObject(0).optBoolean("video")) && !pilot.wants(j.source, true)) {
      finish(j, "failed", "photo");
    } else if (j.source.isEmpty() && !store.hasAccount(account(j))) {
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
    loading++;
    if (current == j) current = null;
    if (page() != null) page().rest();
    main.post(this::step);
    files.execute(
        () -> {
          try {
            JSONObject e = bring(j);
            main.post(
                () -> {
                  loading--;
                  if (jobs.contains(j)) done(e, j);
                  else wipe(e);
                  jobs.remove(j);
                  finish(j, "", "");
                });
          } catch (Net.Refused e) {
            // The address of a file lives a few hours; the post is read anew.
            main.post(
                () -> {
                  loading--;
                  j.item = null;
                  finish(j, "failed", "file");
                });
          } catch (Exception e) {
            android.util.Log.w("MultiFaceSave", "post failed", e);
            String why = e instanceof IOException ? String.valueOf(e.getMessage()) : "";
            main.post(
                () -> {
                  loading--;
                  finish(j, "failed", "io:" + why);
                });
          }
        });
  }

  /** While it downloads, the screen and the notification get fresh numbers. */
  private void tick(Job j) {
    if (!jobs.contains(j) || !j.state.matches("downloading|cleaning")) return;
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
    String print = "";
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
        if (!pictured) {
          pictured = Gallery.thumb(ready, video, new File(thumbs(), id + ".jpg"));
          if (pictured) print = video ? Gallery.print(ready, new File(thumbs(), id + ".jpg")) : Gallery.look(ready, media.length());
        }
        bytes += ready.length();
        Gallery.Saved s = Gallery.save(app, ready, kind, media.length() > 1 ? i + 1 : 0, hidden());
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
        .put("account", pilot.whose(j.source, account(j)))
        .put("owner", account(j))
        .put("made", Plan.posted(j.post.id()))
        .put("print", print)
        .put("at", System.currentTimeMillis())
        .put("bytes", bytes)
        .put("media", saved)
        .put("video", anyVideo && media.length() == 1)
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
        j.tester,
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
          Store.map(d, "refusals").remove(Testers.key(j.post.site(), j.tester));
        });
    store.register.put(j.post.id(), Register.SAVED);
    if (pilot.arrived(e)) return;
    write(e.optString("id"));
  }

  // --------------------------------------------------------------- titles

  void write(String id) {
    JSONObject e = store.entry(id);
    if (e == null || writing.contains(id)) return;
    // It was here before, with its words: they stay the same, also on another phone.
    if (e.optString("ai").isEmpty() && pilot.kept(e)) {
      changed();
      return;
    }
    writing.add(id);
    changed();
    String caption = e.optString("caption");
    JSONObject first = e.optJSONArray("media") == null ? null : e.optJSONArray("media").optJSONObject(0);
    String film = first != null && first.optString("mime").startsWith("video") ? first.optString("uri") : "";
    String picture = first != null && first.optString("mime").startsWith("image") ? first.optString("uri") : "";
    JSONArray before = new JSONArray();
    for (JSONObject x : pilot.entries()) if (x != e && x.optString("account").equals(e.optString("account")) && x.optJSONArray("titles") != null && before.length() < 8) before.put(x.optJSONArray("titles").optString(0));
    boolean about = !e.has("about");
    writer.execute(
        () -> {
          JSONObject v = null;
          String tells = "";
          try {
            if (!picture.isEmpty() && Captions.wordless(caption)) {
              v = Net.picture(store.keys(), Gallery.small(app, picture), store.setting("language"), store.setting("style"), before.toString());
            } else if (Captions.wordless(caption)) {
              // The caption's own emojis, else some that fit the video.
              String own = Captions.emojis(Captions.clean(caption), 5);
              if (own.isEmpty()) own = Net.emojis(store.keys(), film.isEmpty() ? null : Gallery.scenes(app, film));
              v = new JSONObject().put("titles", new JSONArray().put(own)).put("description", "").put("hashtags", new JSONArray()).put("ai", "emoji");
            } else v = Net.captions(store.keys(), caption, store.setting("language"), store.setting("style"));
            // Two lines about what is seen; they help later when somebody asks something under it.
            if (about) tells = Net.about(store.keys(), film.isEmpty() ? Gallery.small(app, picture) : Gallery.scenes(app, film), Captions.clean(caption));
          } catch (Exception x) {
            android.util.Log.w("MultiFaceSave", "titles failed", x);
          }
          JSONObject r = v;
          String told = tells;
          main.post(() -> {
            if (!told.isEmpty()) store.edit(d -> { if (store.entry(id) != null) store.entry(id).put("about", told); });
            written(id, r);
          });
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
          x.put("ai", r.optString("ai", "ok"));
          if (x.optBoolean("own")) return;
          x.put("titles", r.get("titles"));
          if (!r.getString("description").isEmpty()) x.put("description", r.get("description"));
          if (r.getJSONArray("hashtags").length() > 0) x.put("hashtags", r.get("hashtags"));
        });
    pilot.tick();
    changed();
  }

  /** The words a member wrote; Groq does not write over them. */
  void words(String id, String title, String description) {
    store.edit(
        d -> {
          JSONObject x = store.entry(id);
          if (x == null) return;
          x.put("titles", title.isBlank() ? new JSONArray() : new JSONArray().put(title.trim())).put("description", description.trim()).put("own", true);
          if (x.optString("ai").isEmpty()) x.put("ai", "ok");
        });
    changed();
  }

  /** Asks Groq or Gemini something beside the titles; the answer is null when that failed. */
  interface Thought {
    JSONObject of(String[] keys) throws Exception;
  }

  private final ExecutorService thinker = Executors.newFixedThreadPool(2);

  void think(Thought t, Consumer<JSONObject> then) {
    thinker.execute(() -> {
      JSONObject r = null;
      try {
        r = t.of(store.keys());
      } catch (Exception e) {
        android.util.Log.w("MultiFaceSave", "thought", e);
      }
      JSONObject got = r;
      main.post(() -> then.accept(got));
    });
  }

  /** The files of one post, cleaned and kept: everything but where it belongs. */
  private JSONObject made(String id, List<File> parts, boolean[] video, String about) throws Exception {
    JSONArray media = new JSONArray();
    String print = "";
    boolean pictured = false;
    long bytes = 0;
    for (int i = 0; i < parts.size(); i++) {
      File f = parts.get(i);
      String kind = Gallery.clean(f, video[i]);
      if (i == 0) {
        File thumb = new File(thumbs(), id + ".jpg");
        pictured = Gallery.thumb(f, video[i], thumb);
        print = video[i] ? Gallery.print(f, thumb) : Gallery.look(f, parts.size());
      }
      bytes += f.length();
      Gallery.Saved s = Gallery.save(app, f, kind, parts.size() > 1 ? i + 1 : 0, hidden());
      media.put(new JSONObject().put("uri", s.uri()).put("mime", s.mime()).put("width", s.width()).put("height", s.height()));
    }
    String title = Captions.title(about, 90);
    return new JSONObject().put("id", id).put("at", System.currentTimeMillis()).put("bytes", bytes).put("video", parts.size() == 1 && video[0]).put("thumb", pictured).put("print", print)
        .put("media", media).put("caption", about).put("titles", title.isEmpty() ? new JSONArray() : new JSONArray().put(title))
        .put("description", Captions.description(about)).put("hashtags", new JSONArray(Captions.hashtags(about))).put("ai", "");
  }

  private void keep(JSONObject e) {
    store.edit(d -> d.put("entries", front(e, Store.list(d, "entries"))));
    if (!pilot.arrived(e)) write(e.optString("id"));
  }

  /** The files of a shared folder are here: they become one post. */
  void come(String source, JSONObject item, List<File> parts, Consumer<Boolean> then) {
    files.execute(() -> {
      JSONObject e = null;
      try {
        boolean[] video = new boolean[parts.size()];
        if (item.optString("k").equals("v")) java.util.Arrays.fill(video, true);
        String id = item.optString("p").replaceAll("[^\\w-]", "_") + "_" + System.currentTimeMillis();
        e = made(id, parts, video, item.optString("text").trim());
        e.put("post", item.optString("p")).put("account", source).put("owner", source).put("made", item.optLong("at"));
        // What the client wrote beside the picture goes out as it is; the AI does not write over it.
        if (!item.optString("text").isBlank()) e.put("own", true);
      } catch (Exception x) {
        android.util.Log.w("MultiFaceSave", "folder file", x);
      } finally {
        for (File f : parts) f.delete();
      }
      JSONObject got = e;
      main.post(() -> {
        if (got == null) feed.failed(source, "", item.optString("p"), "failed", "file");
        else {
          store.register.put(item.optString("p"), Register.SAVED);
          keep(got);
        }
        then.accept(got != null);
        changed();
      });
    });
  }

  private boolean picture(Uri u) {
    return String.valueOf(app.getContentResolver().getType(u)).startsWith("image");
  }

  /** Pictures that were chosen together are one post, like an album. */
  private void album(List<Uri> all, String office, String about) {
    waiting++;
    changed();
    files.execute(() -> {
      List<File> parts = new ArrayList<>();
      JSONObject e = null;
      try {
        for (Uri u : all) {
          File f = new File(work(), "own" + System.nanoTime());
          parts.add(f);
          try (InputStream in = app.getContentResolver().openInputStream(u); java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
            Gallery.copy(in, o);
          }
        }
        String id = "phone_" + System.currentTimeMillis();
        e = made(id, parts, new boolean[parts.size()], about).put("post", "phone:" + id).put("account", "phone:" + office).put("made", System.currentTimeMillis());
      } catch (Exception x) {
        android.util.Log.w("MultiFaceSave", "own pictures", x);
      } finally {
        for (File f : parts) f.delete();
      }
      JSONObject got = e;
      main.post(() -> {
        waiting--;
        if (got == null) pilot.fileFailed();
        else keep(got);
        changed();
      });
    });
  }

  /** A client's own file from the phone: a copy is cleaned and joins the line of that office. */
  void take(List<Uri> chosen, String office, String about) {
    List<Uri> pictures = new ArrayList<>();
    List<Uri> files_ = new ArrayList<>();
    for (Uri u : chosen) (picture(u) ? pictures : files_).add(u);
    if (!pictures.isEmpty()) album(pictures.subList(0, Math.min(40, pictures.size())), office, about);
    for (Uri u : files_) {
      waiting++;
      changed();
      files.execute(
          () -> {
            JSONObject e = null;
            File f = new File(work(), "own" + System.nanoTime());
            try {
              try (InputStream in = app.getContentResolver().openInputStream(u); java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
                Gallery.copy(in, o);
              }
              String id = "phone_" + System.currentTimeMillis();
              e = made(id, List.of(f), new boolean[] {true}, about).put("post", "phone:" + id).put("account", "phone:" + office).put("made", System.currentTimeMillis());
            } catch (Exception x) {
              android.util.Log.w("MultiFaceSave", "own file", x);
            } finally {
              f.delete();
            }
            JSONObject got = e;
            main.post(
                () -> {
                  waiting--;
                  if (got == null) pilot.fileFailed();
                  else keep(got);
                  changed();
                });
          });
    }
  }

  private static JSONArray front(JSONObject e, JSONArray old) {
    JSONArray list = new JSONArray().put(e);
    for (int i = 0; i < old.length(); i++) list.put(old.opt(i));
    return list;
  }

  int waiting() {
    return waiting;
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

  /** Videos lie inside the app, unless a member wants them in the Gallery. */
  boolean hidden() {
    return !store.setting("gallery").equals("1");
  }

  private boolean moving;

  /** Takes one video of an older version out of the Gallery and into the app. True while there is one. */
  boolean moveIn() {
    if (moving) return true;
    if (!hidden()) return false;
    for (JSONObject e : pilot.entries()) {
      JSONArray media = e.optJSONArray("media");
      for (int i = 0; media != null && i < media.length(); i++) {
        JSONObject m = media.optJSONObject(i);
        String was = m.optString("uri");
        if (!was.startsWith("content://media/") || m.optBoolean("stays")) continue;
        moving = true;
        String kind = m.optString("mime").startsWith("video") ? "mp4" : "jpg";
        files.execute(() -> {
          String now = "";
          File part = new File(work(), "in");
          try {
            try (InputStream in = app.getContentResolver().openInputStream(Uri.parse(was)); java.io.FileOutputStream o = new java.io.FileOutputStream(part)) {
              Gallery.copy(in, o);
            }
            if (part.length() > 0) now = Gallery.save(app, part, kind, 0, true).uri();
          } catch (Exception x) {
            android.util.Log.w("MultiFaceSave", "not moved in", x);
          } finally {
            part.delete();
          }
          String to = now;
          main.post(() -> {
            store.edit(d -> {
              if (to.isEmpty()) m.put("stays", true);
              else m.put("uri", to);
            });
            store.flush();
            moving = false;
            if (to.isEmpty()) return;
            try {
              app.getContentResolver().delete(Uri.parse(was), null, null);
            } catch (RuntimeException x) {
              android.util.Log.w("MultiFaceSave", "stays in the Gallery", x);
            }
          });
        });
        return true;
      }
    }
    return false;
  }

  /** A copy for the phone's Gallery; the one here stays. */
  void toGallery(String id, Consumer<Boolean> answer) {
    JSONArray media = store.entry(id).optJSONArray("media");
    files.execute(() -> {
      boolean ok = media != null;
      for (int i = 0; ok && i < media.length(); i++) {
        JSONObject m = media.optJSONObject(i);
        File part = new File(work(), "out");
        try (InputStream in = app.getContentResolver().openInputStream(Uri.parse(m.optString("uri"))); java.io.FileOutputStream o = new java.io.FileOutputStream(part)) {
          Gallery.copy(in, o);
          Gallery.save(app, part, m.optString("mime").startsWith("video") ? "mp4" : "jpg", i, false);
        } catch (Exception x) {
          ok = false;
        } finally {
          part.delete();
        }
      }
      boolean r = ok;
      main.post(() -> answer.accept(r));
    });
  }

  void delete(String id, boolean gallery) {
    JSONObject e = store.entry(id);
    if (e == null) return;
    if (gallery) wipe(e);
    else new File(thumbs(), id + ".jpg").delete();
    forget(java.util.Set.of(id));
  }

  /** Several videos with their files. */
  void deleteAll(List<JSONObject> all) {
    java.util.Set<String> ids = new java.util.HashSet<>();
    for (JSONObject e : all) {
      wipe(e);
      ids.add(e.optString("id"));
    }
    if (!ids.isEmpty()) forget(ids);
  }

  /** The files of a video: from the Gallery, and its small picture. */
  private void wipe(JSONObject e) {
    JSONArray media = e.optJSONArray("media");
    for (int i = 0; media != null && i < media.length(); i++) {
      try {
        Uri at = Uri.parse(media.getJSONObject(i).getString("uri"));
        if (Files.ours(at.toString())) Files.file(app, at).delete();
        else app.getContentResolver().delete(at, null, null);
      } catch (Exception x) {
        android.util.Log.w("MultiFaceSave", "not deleted", x);
      }
    }
    new File(thumbs(), e.optString("id") + ".jpg").delete();
  }

  private void forget(java.util.Set<String> ids) {
    store.edit(
        d -> {
          JSONArray list = new JSONArray();
          JSONArray old = Store.list(d, "entries");
          for (int i = 0; i < old.length(); i++) {
            if (!ids.contains(old.getJSONObject(i).optString("id"))) list.put(old.get(i));
          }
          d.put("entries", list);
        });
    changed();
  }

  /** What is on its way from this profile is not wanted any more. */
  void dropFrom(String source) {
    for (Job j : new ArrayList<>(jobs)) if (j.source.equals(source)) drop(j.no);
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

  boolean writing(String id) {
    return writing.contains(id);
  }

  /** Each testing account: is it signed in, does it wait, and whose profiles it reads. */
  private JSONArray testers() throws JSONException {
    JSONArray out = new JSONArray();
    long now = System.currentTimeMillis();
    for (String site : new String[] {Links.IG, Links.TT}) {
      for (String id : testers.of(site)) {
        JSONArray own = new JSONArray();
        for (JSONObject o : pilot.offices()) {
          JSONArray s = o.optJSONArray("sources");
          for (int i = 0; s != null && i < s.length(); i++) if (Feed.site(s.optString(i)).equals(site) && testers.reader(s.optString(i)).equals(id)) own.put(s.optString(i));
        }
        String k = Testers.key(site, id);
        long pause = store.pausedUntil(k);
        out.put(new JSONObject().put("site", site).put("id", id).put("signed", signedIn(site, id)).put("stopped", Store.map(store.live(), "stopped").optString(k)).put("pause", pause > now ? pause : 0).put("reads", own));
      }
    }
    return out;
  }

  /** All the page needs to draw itself; the sealed keys stay out. */
  JSONObject view() {
    JSONObject v = new JSONObject();
    try {
      JSONObject d = store.live();
      v.put("jobs", running());
      v.put("entries", pilot.cards());
      v.put("accounts", Store.list(d, "accounts"));
      JSONArray keys = new JSONArray();
      JSONArray all = Store.list(d, "keys");
      for (int i = 0; i < all.length(); i++) {
        JSONObject k = all.getJSONObject(i);
        keys.put(new JSONObject().put("name", k.optString("name")).put("end", k.optString("end")));
      }
      v.put("keys", keys);
      v.put("settings", Store.map(d, "settings"));
      v.put("signed", new JSONObject().put(Links.IG, signedIn(Links.IG)).put(Links.TT, signedIn(Links.TT)));
      v.put("testers", testers());
      v.put("version", app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName);
      pilot.view(v);
    } catch (JSONException | android.content.pm.PackageManager.NameNotFoundException e) {
      android.util.Log.w("MultiFaceSave", "view", e);
    }
    return v;
  }
}
