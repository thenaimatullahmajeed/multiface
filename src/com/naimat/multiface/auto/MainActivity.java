package com.naimat.multiface.auto;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One Facebook app, one Page, one video, one button. */
public final class MainActivity extends Activity implements SharedPreferences.OnSharedPreferenceChangeListener {
  private static final int INK = Color.parseColor("#14162A");
  private static final int GREY = Color.parseColor("#565A70");
  private static final int VIOLET = Color.parseColor("#4B32C9");
  private static final int GREEN = Color.parseColor("#1B7A55");
  private static final int PICK = 3;

  private SharedPreferences saved;
  private LinearLayout root;
  private TextView helper;
  private TextView app;
  private TextView file;
  private TextView title;
  private TextView more;
  private TextView go;
  private TextView pause;
  private EditText page;
  private EditText caption;
  private EditText minutes;
  private Switch tell;
  private Uri video;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    saved = getSharedPreferences("auto", MODE_PRIVATE);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    String v = saved.getString("video", "");
    if (!v.isEmpty()) video = Uri.parse(v);
    build();
    if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
    check(getIntent());
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    check(i);
  }

  /** Only a test build can be started from a computer. */
  private void check(Intent i) {
    if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0 || Poster.me == null) return;
    if (i.hasExtra("pause")) Poster.me.pause(i.getBooleanExtra("pause", false));
    if (!i.hasExtra("page")) return;
    Job j = new Job(i.getStringExtra("app"), i.getStringExtra("page"), i.getStringExtra("caption"), Uri.parse(i.getStringExtra("video")));
    root.postDelayed(() -> Poster.me.begin(j, i.getIntExtra("minutes", 0)), 800);
  }

  @Override
  protected void onResume() {
    super.onResume();
    saved.registerOnSharedPreferenceChangeListener(this);
    draw();
  }

  @Override
  protected void onPause() {
    super.onPause();
    saved.unregisterOnSharedPreferenceChangeListener(this);
    keep();
  }

  @Override
  public void onSharedPreferenceChanged(SharedPreferences p, String key) {
    draw();
  }

  private void keep() {
    saved.edit().putString("page", page.getText().toString()).putString("caption", caption.getText().toString())
        .putBoolean("tell", tell.isChecked()).putString("minutes", minutes.getText().toString()).apply();
  }

  // ------------------------------------------------------------- the screen

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private GradientDrawable round(int color, int r) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(r));
    return d;
  }

  private TextView text(String s, int size, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    return t;
  }

  private void add(View v, int top) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.topMargin = dp(top);
    root.addView(v, p);
  }

  private TextView row(String name) {
    add(text(name, 14, GREY, false), 16);
    TextView t = text("", 16, INK, true);
    t.setBackground(round(Color.WHITE, 16));
    t.setPadding(dp(16), dp(15), dp(16), dp(15));
    add(t, 6);
    return t;
  }

  private EditText box(String name, String value, int lines) {
    add(text(name, 14, GREY, false), 16);
    EditText e = new EditText(this);
    e.setText(value);
    e.setTextSize(16);
    e.setTextColor(INK);
    e.setBackground(round(Color.WHITE, 16));
    e.setPadding(dp(16), dp(14), dp(16), dp(14));
    e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | (lines > 1 ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
    e.setMinLines(lines);
    e.setGravity(Gravity.TOP);
    add(e, 6);
    return e;
  }

  private void build() {
    ScrollView s = new ScrollView(this);
    s.setFitsSystemWindows(true);
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(dp(16), dp(18), dp(16), dp(28));
    s.addView(root);
    setContentView(s);

    add(text("MultiFace Auto", 26, INK, true), 0);
    LinearLayout result = new LinearLayout(this);
    result.setOrientation(LinearLayout.VERTICAL);
    result.setBackground(round(Color.WHITE, 20));
    result.setPadding(dp(16), dp(14), dp(16), dp(14));
    title = text("", 18, INK, true);
    more = text("", 15, GREY, false);
    result.addView(title);
    result.addView(more);
    add(result, 14);

    helper = row("Pressing buttons");
    helper.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
    app = row("Facebook app");
    app.setOnClickListener(v -> choose());
    page = box("Page name, exactly as Facebook writes it", saved.getString("page", ""), 1);
    file = row("Video");
    file.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE), PICK));
    caption = box("Caption", saved.getString("caption", ""), 3);

    tell = new Switch(this);
    tell.setText("Tell the team first");
    tell.setTextSize(16);
    tell.setTextColor(INK);
    tell.setTypeface(Typeface.DEFAULT_BOLD);
    tell.setChecked(saved.getBoolean("tell", false));
    tell.setBackground(round(Color.WHITE, 16));
    tell.setPadding(dp(16), dp(14), dp(12), dp(14));
    tell.setOnCheckedChangeListener((b, on) -> { keep(); draw(); });
    add(tell, 18);
    minutes = box("Minutes to answer, then it posts by itself", saved.getString("minutes", "30"), 1);
    minutes.setInputType(InputType.TYPE_CLASS_NUMBER);

    go = text("", 17, Color.WHITE, true);
    go.setGravity(Gravity.CENTER);
    go.setPadding(0, dp(17), 0, dp(17));
    go.setOnClickListener(v -> post());
    add(go, 20);
    pause = text("", 16, INK, true);
    pause.setGravity(Gravity.CENTER);
    pause.setPadding(0, dp(15), 0, dp(15));
    pause.setBackground(round(Color.parseColor("#E4E6EE"), 18));
    pause.setOnClickListener(v -> { if (Poster.me != null) Poster.me.pause(!Poster.me.paused()); draw(); });
    add(pause, 10);
    TextView send = text("Send the report", 16, VIOLET, true);
    send.setGravity(Gravity.CENTER);
    send.setPadding(0, dp(16), 0, dp(10));
    send.setOnClickListener(v -> report());
    add(send, 4);
  }

  private void draw() {
    boolean on = Poster.me != null;
    helper.setText(on ? "Allowed" : "Press here, choose MultiFace Auto, turn it on");
    helper.setTextColor(on ? GREEN : Color.parseColor("#A3283D"));
    String a = saved.getString("app", "");
    app.setText(a.isEmpty() ? "Choose the app" : a);
    file.setText(video == null ? "Choose a video" : saved.getString("videoName", "Chosen"));
    title.setText(saved.getString("title", "Ready"));
    more.setText(saved.getString("more", "Fill in the lines below, then post."));
    boolean busy = on && Poster.me.busy();
    go.setText(busy ? "Working" : tell.isChecked() ? "Tell the team, then post" : "Post now");
    go.setBackground(round(busy ? GREY : VIOLET, 18));
    pause.setText(on && Poster.me.paused() ? "Resume" : "Pause");
    minutes.setEnabled(tell.isChecked());
    minutes.setTextColor(tell.isChecked() ? INK : Color.parseColor("#A9ADBC"));
  }

  /** Every app on the phone that takes a video for a Feed; the clones too. */
  private void choose() {
    PackageManager pm = getPackageManager();
    Map<String, String> found = new LinkedHashMap<>();
    for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_SEND).setType("video/mp4"), 0)) {
      String id = r.activityInfo.packageName;
      if (Steps.low(String.valueOf(r.loadLabel(pm))).contains("feed") && !id.contains("instagram")) {
        found.put(id, r.activityInfo.applicationInfo.loadLabel(pm) + "\n" + id);
      }
    }
    if (found.isEmpty()) {
      say("No Facebook app here takes videos");
      return;
    }
    List<String> ids = new ArrayList<>(found.keySet());
    new AlertDialog.Builder(this)
        .setTitle("Facebook app")
        .setItems(found.values().toArray(new String[0]), (d, i) -> saved.edit().putString("app", ids.get(i)).apply())
        .show();
  }

  private void say(String s) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show();
  }

  private void post() {
    keep();
    String p = page.getText().toString().trim();
    String c = caption.getText().toString().trim();
    String a = saved.getString("app", "");
    if (Poster.me == null) say("First allow pressing buttons");
    else if (Poster.me.busy()) say("One post is running");
    else if (a.isEmpty()) say("Choose the Facebook app");
    else if (p.isEmpty()) say("Write the Page name");
    else if (video == null) say("Choose a video");
    else if (c.isEmpty()) say("Write a caption");
    else if (video.toString().equals(saved.getString("sent", ""))) {
      new AlertDialog.Builder(this)
          .setMessage("This video was already posted from here. Post it again?")
          .setNegativeButton("No", null)
          .setPositiveButton("Post again", (d, w) -> begin(a, p, c))
          .show();
    } else begin(a, p, c);
  }

  private void begin(String a, String p, String c) {
    int m = 0;
    if (tell.isChecked()) {
      try {
        m = Math.max(1, Math.min(720, Integer.parseInt(minutes.getText().toString().trim())));
      } catch (NumberFormatException e) {
        m = 30;
      }
    }
    Poster.me.begin(new Job(a, p, c, video), m);
    draw();
  }

  /** The video is copied into the Gallery, because Facebook reads it from there. */
  @Override
  protected void onActivityResult(int code, int result, Intent data) {
    super.onActivityResult(code, result, data);
    if (code != PICK || result != RESULT_OK || data == null || data.getData() == null) return;
    Uri from = data.getData();
    file.setText("Getting the video ready...");
    new Thread(
            () -> {
              Uri to = null;
              String name = "Post-" + System.currentTimeMillis() + ".mp4";
              try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MultiFace");
                to = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
                if (to == null) throw new IOException("No room");
                try (InputStream in = getContentResolver().openInputStream(from);
                    OutputStream out = getContentResolver().openOutputStream(to)) {
                  if (in == null || out == null) throw new IOException("Not there");
                  byte[] b = new byte[256 * 1024];
                  for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                }
              } catch (IOException | RuntimeException e) {
                to = null;
              }
              Uri got = to;
              runOnUiThread(
                  () -> {
                    if (got == null) say("This video could not be read");
                    else {
                      video = got;
                      saved.edit().putString("video", got.toString()).putString("videoName", name).apply();
                    }
                    draw();
                  });
            })
        .start();
  }

  private void report() {
    try {
      Uri u = Report.zip(this);
      Intent i = new Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      i.setClipData(ClipData.newRawUri("", u));
      startActivity(Intent.createChooser(i, "Send the report"));
    } catch (IOException | RuntimeException e) {
      say("The report could not be made");
    }
  }
}
