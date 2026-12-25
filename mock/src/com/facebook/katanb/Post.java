package com.facebook.katanb;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.*;
import java.io.InputStream;

/** The screens of the team's recording, for trying the helper without Facebook. */
public class Post extends Activity {
  String caption = "", mode;
  SharedPreferences p;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    p = getSharedPreferences("m", 0);
    Intent i = getIntent();
    if (i.hasExtra("mode")) { p.edit().putString("mode", i.getStringExtra("mode")).putInt("opened", 0).commit(); finish(); return; }
    mode = p.getString("mode", "ok");
    int n = p.getInt("opened", 0) + 1;
    p.edit().putInt("opened", n).commit();
    long size = 0;
    try (InputStream in = getContentResolver().openInputStream((Uri) i.getParcelableExtra(Intent.EXTRA_STREAM))) { byte[] a = new byte[65536]; for (int k; (k = in.read(a)) > 0; ) size += k; } catch (Exception e) { Log.i("FaceCopy", "no video " + e); }
    Log.i("FaceCopy", "opened " + n + " as " + i.getComponent().getShortClassName() + " video " + size);
    if (mode.equals("login")) { LinearLayout l = page("Facebook"); add(l, "Mobile number or email"); add(l, "Log in"); add(l, "Forgot password?"); return; }
    if (mode.equals("strange") || mode.equals("strange_once") && n == 1) { LinearLayout l = page("Something new"); add(l, "Try our new thing"); add(l, "Not now"); return; }
    compose();
  }

  LinearLayout page(String title) { LinearLayout l = new LinearLayout(this); l.setOrientation(1); l.setPadding(30, 120, 30, 30); setContentView(l); add(l, title); return l; }
  TextView add(LinearLayout l, String s) { TextView t = new TextView(this); t.setText(s); t.setTextSize(20); t.setPadding(0, 24, 0, 24); l.addView(t); return t; }

  void compose() {
    LinearLayout l = page("New post");
    add(l, mode.equals("wrongpage") ? "My Own Profile" : "Viral V Video");
    add(l, "People"); add(l, "Location");
    TextView c = add(l, caption.isEmpty() ? "What\u2019s on your mind?" : caption);
    c.setOnClickListener(v -> text());
    add(l, "Add media");
    LinearLayout box = new LinearLayout(this); add(box, "Next"); box.setOnClickListener(v -> settings()); l.addView(box);
  }

  void text() {
    LinearLayout l = page("Add text");
    EditText e = new EditText(this); e.setHint("What's on your mind?"); e.setText(caption);
    add(l, "Done").setOnClickListener(v -> { caption = e.getText().toString(); compose(); });
    l.addView(e); e.requestFocus();
  }

  void settings() {
    LinearLayout l = page("Reel Settings");
    add(l, caption);
    add(l, "Brand partner tagging can now be found in Brand partnerships.");
    add(l, "Share to groups");
    Switch s = new Switch(this); s.setText("Boost post"); s.setChecked(mode.equals("boost")); l.addView(s);
    add(l, "Share to your story");
    Button b = new Button(this); b.setAllCaps(false); b.setText("Share now"); b.setEnabled(false); l.addView(b);
    b.postDelayed(() -> b.setEnabled(true), 5000);
    b.setOnClickListener(v -> {
      p.edit().putInt("shared", p.getInt("shared", 0) + 1).commit();
      Log.i("FaceCopy", "SHARED " + p.getInt("shared", 0) + " caption " + caption.replace('\n', ' '));
      if (mode.equals("hang")) return;
      b.postDelayed(this::finish, 2500);
    });
  }
}
