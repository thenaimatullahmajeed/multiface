package com.naimat.studio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebRequestError;

/**
 * YouTube Studio for one office. The page is Google's own, and so is the
 * sign-in; this app only keeps it apart from the other offices.
 */
public final class MainActivity extends Activity {
  private static final String HOME = "https://studio.youtube.com/";
  private static final Pattern CHANNEL =
      Pattern.compile("^https://studio\\.youtube\\.com/channel/(UC[\\w-]{22})");
  private static final int PICK = 7;

  private static GeckoRuntime runtime;

  private SharedPreferences saved;
  private GeckoSession session;
  private ProgressBar line;
  private TextView note;
  private final TextView[] tabs = new TextView[4];
  private boolean canGoBack;
  private String url = "";
  /** The video another app sent, until Studio asks for a file. */
  private Uri video;
  private GeckoSession.PromptDelegate.FilePrompt asked;
  private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> answer;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    saved = getSharedPreferences("studio", MODE_PRIVATE);
    if (runtime == null) runtime = GeckoRuntime.create(getApplicationContext());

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
    GeckoView page = new GeckoView(this);
    page.coverUntilFirstPaint(getColor(R.color.ground));
    root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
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
    if (!take(getIntent())) session.loadUri(HOME);
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    take(i);
  }

  /** A video shared from MultiFace Save or the Gallery. */
  private boolean take(Intent i) {
    if (!Intent.ACTION_SEND.equals(i.getAction())) return false;
    Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
    if (u == null) return false;
    video = u;
    say("Video for Office " + BuildConfig.OFFICE + " is here. Press Select files, it goes in by itself.");
    go("/videos/upload?d=ud");
    return true;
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
    note.setText(s);
    note.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
  }

  private View bar() {
    LinearLayout bar = new LinearLayout(this);
    bar.setBackgroundColor(getColor(R.color.bar));
    bar.setGravity(Gravity.CENTER_VERTICAL);
    String[] names = {"Stats", "Videos", "Upload", "Earnings"};
    String[] to = {"/analytics/tab-overview/period-default", "/videos/upload", "/videos/upload?d=ud", "/monetization"};
    for (int i = 0; i < names.length; i++) {
      String path = to[i];
      tabs[i] = text(names[i], 14);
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
    m.getMenu().add(0, 4, 0, "Sign out of Office " + BuildConfig.OFFICE);
    m.setOnMenuItemClickListener(
        i -> {
          switch (i.getItemId()) {
            case 1 -> session.loadUri(HOME);
            case 2 -> session.reload();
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

  private void signOut() {
    new AlertDialog.Builder(this)
        .setMessage("Sign out of Office " + BuildConfig.OFFICE + "? The other offices stay signed in.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Sign out",
            (d, w) ->
                runtime
                    .getStorageController()
                    .clearData(StorageController.ClearFlags.ALL)
                    .accept(
                        x -> {
                          saved.edit().remove("channel").apply();
                          session.loadUri(HOME);
                        }))
        .show();
  }

  /** A part of Studio, once the channel is known; before that the sign-in. */
  private void go(String path) {
    String channel = saved.getString("channel", "");
    session.loadUri(channel.isEmpty() ? HOME : HOME + "channel/" + channel + path);
  }

  /** Google's sign-in reads best in phone size; Studio needs its full page. */
  private void size(String to) {
    boolean studio = to.startsWith(HOME) && !saved.getBoolean("phone", false);
    GeckoSessionSettings s = session.getSettings();
    s.setViewportMode(
        studio ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
  }

  private void at(String u) {
    url = u;
    Matcher m = CHANNEL.matcher(u);
    if (m.find()) saved.edit().putString("channel", m.group(1)).apply();
    int on = u.contains("/analytics") ? 0 : u.contains("d=ud") ? 2 : u.contains("/videos") ? 1 : u.contains("/monetization") ? 3 : -1;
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
    }

    @Override
    public void onCanGoBack(GeckoSession s, boolean can) {
      canGoBack = can;
    }

    @Override
    public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest r) {
      // "Open in the app" links would leave this office's sign-in.
      if (!r.uri.startsWith("https://") && !r.uri.startsWith("about:")) return GeckoResult.deny();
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
      say(e.category == WebRequestError.ERROR_CATEGORY_NETWORK ? "No internet. Press the number, then Reload." : "The page did not open. Press the number, then Reload.");
      return null;
    }
  }

  private final class Progress implements GeckoSession.ProgressDelegate {
    @Override
    public void onPageStart(GeckoSession s, String u) {
      if (video == null) say("");
      line.setVisibility(View.VISIBLE);
    }

    @Override
    public void onProgressChange(GeckoSession s, int percent) {
      line.setProgress(percent);
    }

    @Override
    public void onPageStop(GeckoSession s, boolean ok) {
      line.setVisibility(View.INVISIBLE);
    }
  }

  private final class Prompts implements GeckoSession.PromptDelegate {
    @Override
    public GeckoResult<PromptResponse> onFilePrompt(GeckoSession s, FilePrompt p) {
      if (video != null) {
        Uri u = video;
        video = null;
        say("");
        return GeckoResult.fromValue(p.confirm(MainActivity.this, u));
      }
      asked = p;
      answer = new GeckoResult<>();
      Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
      if (p.mimeTypes != null && p.mimeTypes.length > 0) i.putExtra(Intent.EXTRA_MIME_TYPES, p.mimeTypes);
      try {
        startActivityForResult(i, PICK);
      } catch (ActivityNotFoundException e) {
        return GeckoResult.fromValue(p.dismiss());
      }
      return answer;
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
    boolean got = result == RESULT_OK && data != null && data.getData() != null;
    answer.complete(got ? asked.confirm(this, data.getData()) : asked.dismiss());
    answer = null;
    asked = null;
  }
}
