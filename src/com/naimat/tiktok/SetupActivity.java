package com.naimat.tiktok;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Process;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Before the sign-in: the phone's internet, or a proxy and nothing but the proxy. */
public final class SetupActivity extends Activity {
  private static final int INK = Color.parseColor("#14162A");
  private static final int GREY = Color.parseColor("#565A70");
  private static final int VIOLET = Color.parseColor("#4B32C9");

  private LinearLayout root;
  private LinearLayout direct;
  private LinearLayout only;
  private LinearLayout part;
  private EditText name;
  private EditText box;
  private TextView test;
  private TextView result;
  private TextView go;
  private boolean useProxy;
  private Proxy tested;
  private String country = "";
  private String zone = "";

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    // The pasted line holds a password.
    if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    getWindow().setStatusBarColor(Color.parseColor("#F5F6F8"));
    getWindow().setNavigationBarColor(Color.parseColor("#F5F6F8"));
    getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    useProxy = Proxy.choice(this).equals("proxy");
    ScrollView s = new ScrollView(this);
    s.setBackgroundColor(Color.parseColor("#F5F6F8"));
    s.setFitsSystemWindows(true);
    s.setFillViewport(true);
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(dp(16), dp(20), dp(16), dp(24));
    s.addView(root);
    setContentView(s);

    add(root, text(getApplicationInfo().loadLabel(getPackageManager()).toString(), 15, GREY, true), 0);
    add(root, text("Which internet for this account?", 25, INK, true), 2);
    add(root, text("Name of the office or client", 14, GREY, false), 18);
    name = box(Proxy.saved(this).getString("name", ""), "Client Ali", false);
    add(root, name, 6);
    direct = option("Phone internet", "For office accounts");
    direct.setOnClickListener(v -> pick(false));
    add(root, direct, 18);
    only = option("Proxy only", "For a client in another country");
    only.setOnClickListener(v -> pick(true));
    add(root, only, 10);

    part = new LinearLayout(this);
    part.setOrientation(LinearLayout.VERTICAL);
    add(part, text("Paste the line from the proxy seller", 14, GREY, false), 18);
    box = box("", "host:port:user:password", true);
    add(part, box, 6);
    TextView paste = button("Paste", Color.parseColor("#E4E6EE"), INK);
    paste.setOnClickListener(v -> paste());
    add(part, paste, 8);
    test = button("Test the proxy", VIOLET, Color.WHITE);
    test.setOnClickListener(v -> test());
    add(part, test, 8);
    result = text("Not tested yet", 15, INK, true);
    result.setPadding(dp(16), dp(14), dp(16), dp(14));
    add(part, result, 12);
    add(root, part, 0);
    View space = new View(this);
    root.addView(space, new LinearLayout.LayoutParams(-1, dp(20), 1));
    go = button("", VIOLET, Color.WHITE);
    go.setOnClickListener(v -> done());
    add(root, go, 0);
    if (useProxy) show("Now: " + Proxy.name(Proxy.saved(this).getString("country", "")) + ". Paste a line only to change it.", "#E9EBF1");
    else show("Not tested yet", "#E9EBF1");
    draw();
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private static void add(LinearLayout to, View v, int top) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.topMargin = Math.round(top * v.getResources().getDisplayMetrics().density);
    to.addView(v, p);
  }

  private TextView text(String s, int size, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    return t;
  }

  private GradientDrawable round(int color, int r) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(r));
    return d;
  }

  private TextView button(String s, int bg, int ink) {
    TextView t = text(s, 16, ink, true);
    t.setGravity(Gravity.CENTER);
    t.setBackground(round(bg, 18));
    t.setPadding(0, dp(16), 0, dp(16));
    return t;
  }

  private EditText box(String value, String hint, boolean secret) {
    EditText e = new EditText(this);
    e.setText(value);
    e.setHint(hint);
    e.setHintTextColor(Color.parseColor("#73778C"));
    e.setTextColor(INK);
    e.setTextSize(16);
    e.setBackground(round(Color.WHITE, 16));
    e.setPadding(dp(16), dp(14), dp(16), dp(14));
    e.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS : InputType.TYPE_TEXT_FLAG_CAP_WORDS));
    if (secret) e.setSaveEnabled(false);
    return e;
  }

  private LinearLayout option(String a, String b) {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(dp(16), dp(15), dp(16), dp(15));
    l.addView(text(a, 17, INK, true));
    l.addView(text(b, 14, GREY, false));
    return l;
  }

  private void pick(boolean proxy) {
    useProxy = proxy;
    draw();
  }

  private boolean ready() {
    return !useProxy || tested != null || box.getText().toString().trim().isEmpty() && Proxy.choice(this).equals("proxy");
  }

  private void draw() {
    for (LinearLayout l : new LinearLayout[] {direct, only}) {
      GradientDrawable d = round(Color.WHITE, 20);
      d.setStroke(dp(2), (l == only) == useProxy ? VIOLET : Color.parseColor("#E1E4EC"));
      l.setBackground(d);
      l.setSelected((l == only) == useProxy);
    }
    part.setVisibility(useProxy ? View.VISIBLE : View.GONE);
    go.setText(ready() ? "Continue" : "Test the proxy first");
    go.setBackground(round(Color.parseColor(ready() ? "#1B7A55" : "#D5D8E2"), 18));
    go.setTextColor(ready() ? Color.WHITE : Color.parseColor("#4A4E63"));
  }

  private void show(String s, String color) {
    result.setText(s);
    result.setBackground(round(Color.parseColor(color), 16));
  }

  private void paste() {
    ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
    if (c != null && c.getItemCount() > 0) box.setText(c.getItemAt(0).coerceToText(this).toString().trim());
    tested = null;
    draw();
  }

  private void test() {
    // The answer stands below, where the keyboard would cover it.
    box.clearFocus();
    getSystemService(InputMethodManager.class).hideSoftInputFromWindow(box.getWindowToken(), 0);
    Proxy p = Proxy.read(box.getText().toString());
    tested = null;
    draw();
    if (p == null) {
      show("Write it as host:port:user:password", "#FDEBD3");
      return;
    }
    show("Testing...", "#E9EBF1");
    test.setEnabled(false);
    new Thread(
            () -> {
              String c = "";
              String z = "";
              String ip = "";
              long from = android.os.SystemClock.elapsedRealtime();
              long took = 0;
              Bridge b = null;
              try {
                b = new Bridge(p);
                String[] a = Proxy.look(b.port());
                took = android.os.SystemClock.elapsedRealtime() - from;
                c = a[0];
                ip = a[1];
                z = Proxy.zone(b.port(), c);
              } catch (Exception e) {
                c = "";
              } finally {
                if (b != null) b.close();
              }
              String got = c;
              String clock = z;
              String seen = (ip.isEmpty() ? "" : "\nSites see " + ip) + "\nAnswers in " + Math.max(1, took / 100) / 10f + " seconds" + (took > 6000 ? ", slow: videos will take long" : "");
              runOnUiThread(
                  () -> {
                    test.setEnabled(true);
                    if (got.isEmpty()) show("This proxy does not work. Check the line and the password, or if it has run out.", "#FDEBD3");
                    else {
                      tested = p;
                      country = got;
                      zone = clock;
                      show(Proxy.name(got) + ", works" + (clock.isEmpty() ? "" : "\nTime zone " + clock.replace('_', ' ') + ", language en-" + got) + seen, "#DFF2E9");
                    }
                    draw();
                  });
            })
        .start();
  }

  private void done() {
    if (!ready()) return;
    boolean was = Proxy.choice(this).equals("proxy");
    boolean signedIn = Proxy.saved(this).getInt("signed", 0) == 1;
    if (signedIn && (was != useProxy || tested != null)) {
      new AlertDialog.Builder(this)
          .setMessage("This account is signed in. With another internet TikTok may ask to confirm it is you. Change it?")
          .setNegativeButton("No", null)
          .setPositiveButton("Change", (d, w) -> save())
          .show();
    } else save();
  }

  private void save() {
    try {
      Proxy.saved(this).edit().putString("name", name.getText().toString().trim()).commit();
      if (!useProxy) Proxy.saved(this).edit().putString("net", "direct").remove("proxy").remove("country").remove("zone").commit();
      else if (tested != null) tested.save(this, country, zone);
    } catch (Exception e) {
      show("The phone could not keep it safely", "#FDEBD3");
      return;
    }
    // The page is started afresh, so the old way out cannot stay in use.
    int old = getIntent().getIntExtra("pid", 0);
    if (old > 0) Process.killProcess(old);
    root.postDelayed(
        () -> {
          startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
          root.postDelayed(() -> Process.killProcess(Process.myPid()), 1500);
        },
        400);
  }
}
