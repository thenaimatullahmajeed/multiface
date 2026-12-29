package com.naimat.multiface.save;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;

/** One office as its own browser: Facebook, YouTube and TikTok side by side, all in its closed room. */
public final class Browse extends Activity {
  static boolean alive;
  private static final int PICK = 1;
  private static final int DARK = Color.parseColor("#14162A");
  private static final int SOFT = Color.parseColor("#B3BDC6");
  private static final int VIOLET = Color.parseColor("#4B32C9");

  private final Handler main = new Handler(Looper.getMainLooper());
  private Rooms rooms;
  private String office = "";
  private String to = "fb";
  private boolean proved;
  private final Map<String, GeckoSession> open = new HashMap<>();
  private final Map<String, String> urls = new HashMap<>();
  private final Map<String, WebExtension.Port> ports = new HashMap<>();
  private final Map<String, TextView> tabs = new HashMap<>();
  private boolean back;
  private GeckoView page;
  private FrameLayout middle;
  private LinearLayout cover;
  private LinearLayout below;
  private ImageView face;
  private TextView name;
  private TextView under;
  private TextView address;
  private TextView size;
  /** Name and address of the account that is signed in here, to be copied. */
  private LinearLayout card;
  private TextView whose;
  private JSONObject signed = new JSONObject();
  private ProgressBar line;
  private GeckoSession.PromptDelegate.FilePrompt asked;
  private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> answer;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    alive = true;
    Web.stay();
    rooms = Rooms.get(this);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(DARK);
    root.setFitsSystemWindows(true);
    root.addView(top(), new LinearLayout.LayoutParams(-1, dp(60)));
    root.addView(sites(), new LinearLayout.LayoutParams(-1, dp(50)));
    root.addView(where(), new LinearLayout.LayoutParams(-1, dp(54)));
    root.addView(card(), new LinearLayout.LayoutParams(-1, dp(46)));
    line = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    root.addView(line, new LinearLayout.LayoutParams(-1, dp(3)));
    middle = new FrameLayout(this);
    middle.setBackgroundColor(Color.WHITE);
    page = new GeckoView(this);
    page.coverUntilFirstPaint(Color.WHITE);
    // After the keyboard closes the page is told its size once more, or its lower half stays empty.
    page.addOnLayoutChangeListener(
        (v, l, t, right, b, ol, ot, or, ob) -> {
          if (ob > ot && b - t > ob - ot + dp(120)) {
            main.postDelayed(() -> edge(1), 150);
            main.postDelayed(() -> edge(0), 350);
          }
        });
    middle.addView(page, new FrameLayout.LayoutParams(-1, -1));
    root.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
    below = new LinearLayout(this);
    below.setBackgroundColor(DARK);
    root.addView(below, new LinearLayout.LayoutParams(-1, dp(58)));
    setContentView(root);
    enter(getIntent());
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    enter(i);
  }

  /** Another office: the pages of the one before are closed first. */
  private void enter(Intent i) {
    String id = String.valueOf(i.getStringExtra("office"));
    String site = i.getStringExtra("to") == null ? "fb" : i.getStringExtra("to");
    String path = i.getStringExtra("path");
    if (!id.equals(office)) {
      shut();
      office = id;
      proved = false;
    }
    Web.person = office;
    Web.tell("person", office);
    cover("Opening", "", false);
    rooms.ready(
        () -> {
          if (isDestroyed()) return;
          dress();
          go(site, path == null ? "" : path);
        });
  }

  private void shut() {
    if (page.getSession() != null) page.releaseSession();
    for (GeckoSession s : open.values()) s.close();
    open.clear();
    urls.clear();
    ports.clear();
  }

  @Override
  protected void onStart() {
    super.onStart();
    if (!office.isEmpty()) {
      Web.person = office;
      Web.tell("person", office);
    }
  }

  @Override
  protected void onStop() {
    super.onStop();
    Web.left();
  }

  @Override
  protected void onDestroy() {
    alive = false;
    main.removeCallbacksAndMessages(null);
    shut();
    Web.rest();
    super.onDestroy();
  }

  @Override
  @SuppressWarnings("deprecation")
  public void onBackPressed() {
    GeckoSession s = open.get(to);
    if (back && s != null) s.goBack();
    else finish();
  }

  // ------------------------------------------------------------- the frame

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private TextView text(String s, int size, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setGravity(Gravity.CENTER);
    t.setMaxLines(1);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    return t;
  }

  private static GradientDrawable round(int color, float r) {
    GradientDrawable g = new GradientDrawable();
    g.setColor(color);
    g.setCornerRadius(r);
    return g;
  }

  private View top() {
    LinearLayout bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackgroundColor(DARK);
    TextView x = text("‹", 30, Color.WHITE, false);
    x.setContentDescription("Back to MultiFace");
    x.setOnClickListener(v -> finish());
    bar.addView(x, new LinearLayout.LayoutParams(dp(48), -1));
    face = new ImageView(this);
    bar.addView(face, new LinearLayout.LayoutParams(dp(38), dp(38)));
    LinearLayout words = new LinearLayout(this);
    words.setOrientation(LinearLayout.VERTICAL);
    words.setGravity(Gravity.CENTER_VERTICAL);
    words.setPadding(dp(12), 0, 0, 0);
    name = text("", 17, Color.WHITE, true);
    under = text("", 13, SOFT, false);
    name.setGravity(Gravity.START);
    under.setGravity(Gravity.START);
    words.addView(name);
    words.addView(under);
    bar.addView(words, new LinearLayout.LayoutParams(0, -1, 1));
    TextView set = text("⚙", 21, Color.WHITE, false);
    set.setContentDescription("Settings of this office");
    set.setOnClickListener(
        v -> {
          startActivity(new Intent(this, MainActivity.class).putExtra("set", office).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
          finish();
        });
    bar.addView(set, new LinearLayout.LayoutParams(dp(48), -1));
    TextView more = text("▾", 20, Color.WHITE, false);
    more.setContentDescription("Another office");
    bar.addView(more, new LinearLayout.LayoutParams(dp(48), -1));
    words.setOnClickListener(v -> others(more));
    more.setOnClickListener(v -> others(more));
    return bar;
  }

  private View sites() {
    LinearLayout bar = new LinearLayout(this);
    bar.setBackgroundColor(Color.WHITE);
    for (String t : Sites.ALL) {
      TextView v = text(Sites.NAME.get(t), 15, DARK, true);
      v.setOnClickListener(x -> go(t, ""));
      tabs.put(t, v);
      bar.addView(v, new LinearLayout.LayoutParams(0, -1, 1));
    }
    TextView plus = text("+", 24, VIOLET, true);
    plus.setContentDescription("Another account of this office");
    plus.setOnClickListener(
        v -> {
          startActivity(new Intent(this, MainActivity.class).putExtra("more", office).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
          finish();
        });
    bar.addView(plus, new LinearLayout.LayoutParams(dp(52), -1));
    return bar;
  }

  private View where() {
    LinearLayout bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setPadding(dp(10), 0, dp(10), 0);
    bar.setBackgroundColor(Color.parseColor("#F5F6F8"));
    address = text("", 14, DARK, false);
    address.setGravity(Gravity.CENTER_VERTICAL);
    address.setPadding(dp(14), 0, dp(14), 0);
    address.setBackground(round(Color.WHITE, dp(20)));
    address.setEllipsize(android.text.TextUtils.TruncateAt.END);
    bar.addView(address, new LinearLayout.LayoutParams(0, dp(40), 1));
    TextView again = text("↻", 20, DARK, true);
    again.setContentDescription("Reload");
    again.setBackground(round(Color.parseColor("#E4E6EE"), dp(20)));
    again.setOnClickListener(
        v -> {
          if (!proved) go(to, "");
          else if (open.get(to) != null) open.get(to).reload();
        });
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(40), dp(40));
    p.setMargins(dp(8), 0, dp(8), 0);
    bar.addView(again, p);
    size = text("Desktop", 13, DARK, true);
    size.setBackground(round(Color.parseColor("#E4E6EE"), dp(20)));
    size.setPadding(dp(14), 0, dp(14), 0);
    // For the report when a site has changed its page: a long press notes its buttons.
    address.setOnLongClickListener(
        v -> {
          report();
          return true;
        });
    size.setOnClickListener(
        v -> {
          getPreferences(MODE_PRIVATE).edit().putBoolean("phone" + to, !phone()).apply();
          fit(urls.getOrDefault(to, ""));
          if (open.get(to) != null) open.get(to).reload();
        });
    bar.addView(size, new LinearLayout.LayoutParams(-2, dp(40)));
    return bar;
  }

  private View card() {
    card = new LinearLayout(this);
    card.setGravity(Gravity.CENTER_VERTICAL);
    card.setPadding(dp(16), 0, dp(10), 0);
    card.setBackgroundColor(Color.parseColor("#E4DEFF"));
    whose = text("", 14, Color.parseColor("#2A1A7C"), true);
    whose.setGravity(Gravity.CENTER_VERTICAL);
    whose.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
    card.addView(whose, new LinearLayout.LayoutParams(0, -1, 1));
    TextView copy = text("Copy", 14, Color.WHITE, true);
    copy.setBackground(round(VIOLET, dp(17)));
    copy.setPadding(dp(16), 0, dp(16), 0);
    copy.setOnClickListener(
        v -> {
          getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("text", mail()));
          copy.setText("Copied");
          main.postDelayed(() -> copy.setText("Copy"), 1500);
        });
    card.addView(copy, new LinearLayout.LayoutParams(-2, dp(34)));
    card.setVisibility(View.GONE);
    return card;
  }

  private String mail() {
    Rooms.Room r = rooms.rooms.get(office);
    return r == null ? "" : r.mail.optString(to);
  }

  /** While nobody is signed in here, it says which account belongs to this place. */
  private void tell() {
    Rooms.Room r = rooms.rooms.get(office);
    String name_ = r == null ? "" : r.names.optString(to);
    String text = (name_.isEmpty() ? "" : name_ + "  ") + mail();
    whose.setText(text);
    card.setVisibility(!mail().isEmpty() && !signed.optBoolean(to) ? View.VISIBLE : View.GONE);
  }

  private boolean phone() {
    return getPreferences(MODE_PRIVATE).getBoolean("phone" + to, false);
  }

  /** A sign-in reads best in phone size; the sites' own work pages need their full width. */
  private void fit(String url) {
    GeckoSession s = open.get(to);
    if (s == null) return;
    boolean small = phone() || Sites.narrow(url);
    size.setText(small ? "Phone" : "Desktop");
    s.getSettings().setViewportMode(small ? GeckoSessionSettings.VIEWPORT_MODE_MOBILE : GeckoSessionSettings.VIEWPORT_MODE_DESKTOP);
  }

  /** Name, picture and country of the office that is open now. */
  private void dress() {
    Rooms.Room r = rooms.rooms.get(office);
    if (r == null) return;
    name.setText(r.name);
    under.setText(r.proxy ? (r.country.isEmpty() ? "Own proxy" : Proxy.name(r.country)) + ", proxy locked" : "Phone internet");
    face.setImageBitmap(picture(r));
    for (String t : Sites.ALL) tabs.get(t).setVisibility(r.gone.optBoolean(t) ? View.GONE : View.VISIBLE);
    tell();
    lights();
  }

  private Bitmap picture(Rooms.Room r) {
    int n = dp(38);
    Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(b);
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    Bitmap own = r.face.isEmpty() ? null : BitmapFactory.decodeFile(r.face);
    if (own != null) {
      Bitmap fit = Bitmap.createScaledBitmap(own, n, n, true);
      p.setShader(new android.graphics.BitmapShader(fit, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
      c.drawCircle(n / 2f, n / 2f, n / 2f, p);
      return b;
    }
    p.setColor(VIOLET);
    c.drawCircle(n / 2f, n / 2f, n / 2f, p);
    p.setColor(Color.WHITE);
    p.setTextSize(n * 0.45f);
    p.setTypeface(Typeface.DEFAULT_BOLD);
    p.setTextAlign(Paint.Align.CENTER);
    c.drawText(r.name.isEmpty() ? "?" : r.name.substring(0, 1).toUpperCase(java.util.Locale.ROOT), n / 2f, n * 0.66f, p);
    return b;
  }

  /** Green: signed in here. Orange: not yet. */
  private void lights() {
    rooms.ask(
        "signed",
        x -> {
          if (!(x instanceof JSONObject o) || isDestroyed()) return;
          signed = o;
          tell();
          for (String t : Sites.ALL) {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setSize(dp(8), dp(8));
            dot.setColor(Color.parseColor(o.optBoolean(t) ? "#1B7A55" : "#E08A00"));
            TextView v = tabs.get(t);
            v.setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null);
            v.setCompoundDrawablePadding(dp(6));
            v.setPadding(dp(10), 0, dp(6), 0);
            v.setContentDescription(Sites.NAME.get(t) + (o.optBoolean(t) ? ", signed in" : ", not signed in"));
          }
        },
        Rooms.jar(office));
  }

  private void others(View at) {
    PopupMenu m = new PopupMenu(this, at);
    Map<Integer, String> ids = new HashMap<>();
    for (Rooms.Room r : rooms.rooms.values()) {
      if (r.id.equals(office)) continue;
      ids.put(ids.size() + 1, r.id);
      m.getMenu().add(0, ids.size(), 0, r.name);
    }
    m.setOnMenuItemClickListener(
        i -> {
          enter(new Intent().putExtra("office", ids.get(i.getItemId())).putExtra("to", to));
          return true;
        });
    m.show();
  }

  private void bar() {
    below.removeAllViews();
    String[] all = Sites.BAR.get(to);
    String url = urls.getOrDefault(to, "");
    for (int i = 0; i < all.length; i += 2) {
      String path = all[i + 1];
      String key = path.replaceAll("^/|/$|/tab-overview.*", "");
      boolean on = path.contains("d=ud") ? url.contains("d=ud") : url.contains(key) && !url.contains("d=ud");
      TextView t = text(all[i], 13, on ? Color.WHITE : SOFT, true);
      t.setOnClickListener(v -> go(to, path));
      below.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }
  }

  private void cover(String head, String more, boolean again) {
    if (cover == null) {
      cover = new LinearLayout(this);
      cover.setOrientation(LinearLayout.VERTICAL);
      cover.setGravity(Gravity.CENTER);
      cover.setPadding(dp(28), 0, dp(28), 0);
      cover.setBackgroundColor(Color.parseColor("#F5F6F8"));
      cover.setClickable(true);
    }
    cover.removeAllViews();
    TextView h = text(head, 21, DARK, true);
    h.setMaxLines(4);
    cover.addView(h);
    TextView m = text(more, 15, Color.parseColor("#565A70"), false);
    m.setMaxLines(6);
    m.setPadding(0, dp(10), 0, dp(18));
    cover.addView(m);
    if (again) {
      TextView a = text("Try again", 16, Color.WHITE, true);
      a.setBackground(round(VIOLET, dp(14)));
      a.setPadding(dp(24), dp(14), dp(24), dp(14));
      a.setOnClickListener(v -> go(to, ""));
      cover.addView(a);
    }
    if (cover.getParent() == null) middle.addView(cover, new FrameLayout.LayoutParams(-1, -1));
  }

  private void edge(int px) {
    FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) page.getLayoutParams();
    p.bottomMargin = px;
    page.setLayoutParams(p);
  }

  // --------------------------------------------------------------- moving

  /** Shows a site of this office, but only after its own internet has answered. */
  private void go(String site, String path) {
    Rooms.Room own = rooms.rooms.get(office);
    if (own != null && own.gone.optBoolean(site)) for (String t : Sites.ALL) if (!own.gone.optBoolean(t)) site = t;
    to = site;
    tell();
    for (String t : Sites.ALL) tabs.get(t).setBackground(t.equals(to) ? under() : null);
    bar();
    address.setText(urls.getOrDefault(to, Sites.base(to)).replaceFirst("https?://(www\\.)?", ""));
    if (!proved) {
      String was = office;
      cover("Checking its internet", "", false);
      rooms.prove(
          office,
          wrong -> {
            if (isDestroyed() || !was.equals(office)) return;
            if (!wrong.isEmpty()) {
              cover(wrong, "This office stays closed. It never goes over to the phone's own internet.", true);
              return;
            }
            proved = true;
            show(path);
          });
      return;
    }
    show(path);
  }

  private GradientDrawable under() {
    GradientDrawable g = new GradientDrawable();
    g.setColor(Color.parseColor("#E4DEFF"));
    return g;
  }

  private void show(String path) {
    GeckoSession s = open.get(to);
    boolean fresh = s == null;
    if (fresh) {
      s = rooms.session(office);
      String site = to;
      s.setNavigationDelegate(new Way(site));
      s.setPromptDelegate(new Prompts());
      s.setContentDelegate(new Content(site));
      s.setProgressDelegate(new Progress(site));
      s.getWebExtensionController().setMessageDelegate(rooms.extension, new Hand(site), "site");
      s.open(rooms.runtime);
      open.put(site, s);
    }
    if (page.getSession() != s) {
      if (page.getSession() != null) page.releaseSession();
      page.setSession(s);
    }
    if (cover != null && cover.getParent() != null) middle.removeView(cover);
    fit(urls.getOrDefault(to, ""));
    if (!path.isEmpty()) s.loadUri(full(path));
    else if (fresh) s.loadUri(door());
  }

  private String door() {
    return Sites.door(to).replace(Sites.base(to), rooms.base(office, to));
  }

  private String full(String path) {
    if (path.startsWith("https://drive.google.com/")) return path;
    if (!to.equals("yt")) return rooms.base(office, to) + path;
    String channel = getSharedPreferences("web", 0).getString("channel" + office, "");
    return channel.isEmpty() ? door() : Sites.base(to) + "/channel/" + channel + path;
  }

  private final class Content implements GeckoSession.ContentDelegate {
    private final String site;

    Content(String site) {
      this.site = site;
    }

    @Override
    public void onCrash(GeckoSession s) {
      again(s);
    }

    @Override
    public void onKill(GeckoSession s) {
      again(s);
    }

    private void again(GeckoSession s) {
      s.open(rooms.runtime);
      s.loadUri(urls.getOrDefault(site, Sites.door(site)));
    }
  }

  private final class Way implements GeckoSession.NavigationDelegate {
    private final String site;

    Way(String site) {
      this.site = site;
    }

    @Override
    public void onLocationChange(GeckoSession s, String u, List<GeckoSession.PermissionDelegate.ContentPermission> p, Boolean gesture) {
      if (u == null || u.startsWith("about:")) return;
      urls.put(site, u);
      Matcher m = Worker.CHANNEL.matcher(u);
      if (m.find()) getSharedPreferences("web", 0).edit().putString("channel" + office, m.group(1)).apply();
      if (!site.equals(to)) return;
      address.setText(u.replaceFirst("https?://(www\\.)?", "").replaceFirst("\\?.*", ""));
      bar();
    }

    @Override
    public void onCanGoBack(GeckoSession s, boolean can) {
      if (site.equals(to)) back = can;
    }

    @Override
    public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest r) {
      // "Open in the app" links would leave this office's sign-in.
      if (!r.uri.startsWith("https://") && !r.uri.startsWith("about:") && !(rooms.debug && r.uri.startsWith("http://"))) return GeckoResult.deny();
      if (site.equals(to)) fit(r.uri);
      return GeckoResult.allow();
    }

    @Override
    public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String u) {
      s.loadUri(u);
      return null;
    }

    @Override
    public GeckoResult<String> onLoadError(GeckoSession s, String u, WebRequestError e) {
      if (!site.equals(to)) return null;
      if (e.category == WebRequestError.ERROR_CATEGORY_PROXY) {
        proved = false;
        Rooms.Room r = rooms.rooms.get(office);
        if (r != null) r.proved = 0;
        cover("The proxy is down", "This office stays closed. It never goes over to the phone's own internet.", true);
      } else cover("The page did not open", "Look at the internet and try again.", true);
      return null;
    }
  }

  private final class Progress implements GeckoSession.ProgressDelegate {
    private final String site;

    Progress(String site) {
      this.site = site;
    }

    @Override
    public void onPageStart(GeckoSession s, String u) {
      if (site.equals(to)) line.setVisibility(View.VISIBLE);
    }

    @Override
    public void onProgressChange(GeckoSession s, int percent) {
      if (site.equals(to)) line.setProgress(percent);
    }

    @Override
    public void onPageStop(GeckoSession s, boolean ok) {
      if (site.equals(to)) line.setVisibility(View.INVISIBLE);
      lights();
    }
  }

  /** For the report: names of the buttons on the page, never what is typed there. */
  private final class Hand implements WebExtension.MessageDelegate, WebExtension.PortDelegate {
    private final String site;

    Hand(String site) {
      this.site = site;
    }

    @Override
    public void onConnect(WebExtension.Port p) {
      ports.put(site, p);
      p.setDelegate(this);
    }

    @Override
    public void onPortMessage(Object m, WebExtension.Port p) {
      if (!(m instanceof JSONObject o) || !o.has("report")) return;
      Web.tell("report", office, "text", o.optString("report"));
      name.setText("The page was noted for the report");
      main.postDelayed(Browse.this::dress, 2500);
    }

    @Override
    public void onDisconnect(WebExtension.Port p) {
      ports.remove(site, p);
    }
  }

  private void report() {
    WebExtension.Port p = ports.get(to);
    if (p == null) return;
    try {
      p.postMessage(new JSONObject().put("report", true));
    } catch (JSONException e) {
      // Plain words always go in.
    }
  }

  private final class Prompts implements GeckoSession.PromptDelegate {
    @Override
    public GeckoResult<PromptResponse> onFilePrompt(GeckoSession s, FilePrompt p) {
      asked = p;
      answer = new GeckoResult<>();
      GeckoResult<PromptResponse> later = answer;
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
      new AlertDialog.Builder(Browse.this)
          .setMessage(p.message)
          .setPositiveButton("OK", null)
          .setOnDismissListener(d -> r.complete(p.dismiss()))
          .show();
      return r;
    }

    @Override
    public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession s, ButtonPrompt p) {
      GeckoResult<PromptResponse> r = new GeckoResult<>();
      new AlertDialog.Builder(Browse.this)
          .setMessage(p.message)
          .setCancelable(false)
          .setNegativeButton("Cancel", (d, w) -> r.complete(p.confirm(ButtonPrompt.Type.NEGATIVE)))
          .setPositiveButton("OK", (d, w) -> r.complete(p.confirm(ButtonPrompt.Type.POSITIVE)))
          .show();
      return r;
    }

    @Override
    public GeckoResult<PromptResponse> onBeforeUnloadPrompt(GeckoSession s, BeforeUnloadPrompt p) {
      GeckoResult<PromptResponse> r = new GeckoResult<>();
      new AlertDialog.Builder(Browse.this)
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
      new AlertDialog.Builder(Browse.this)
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
    Uri from = result == RESULT_OK && data != null ? data.getData() : null;
    if (from == null) {
      a.complete(p.dismiss());
      return;
    }
    // The page can only read a plain file, so it is copied first.
    rooms.net.execute(
        () -> {
          File f = new File(getCacheDir(), "web/own/" + (String.valueOf(getContentResolver().getType(from)).startsWith("image") ? "picture.jpg" : "video.mp4"));
          f.getParentFile().mkdirs();
          boolean ok;
          try (InputStream in = getContentResolver().openInputStream(from); FileOutputStream out = new FileOutputStream(f)) {
            Gallery.copy(in, out);
            ok = f.length() > 0;
          } catch (IOException | RuntimeException e) {
            ok = false;
          }
          boolean got = ok;
          main.post(() -> a.complete(got ? p.confirm(this, Uri.fromFile(f)) : p.dismiss()));
        });
  }
}
