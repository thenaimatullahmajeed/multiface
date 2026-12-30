package com.naimat.multiface.save;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.mozilla.geckoview.GeckoView;

/**
 * Looks over the shoulder of an office at work: the very page that is posting this moment. It is
 * only watched, no touch reaches it, until the member takes over. When the office goes on to its
 * next site, the view goes along.
 */
public final class Live extends Activity {
  static Live me;
  private static final int DARK = Color.parseColor("#14162A");
  private static final int SOFT = Color.parseColor("#B3BDC6");
  private static final int VIOLET = Color.parseColor("#4B32C9");
  private final Handler main = new Handler(Looper.getMainLooper());
  private String office = "";
  private boolean seen;
  private boolean front;
  private Stage stage;
  private GeckoView page;
  private View lid;
  private TextView name;
  private TextView line;
  private TextView note;
  private TextView left;
  private TextView right;
  private Faces faces;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    me = this;
    Web.stay();
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(DARK);
    root.setFitsSystemWindows(true);
    LinearLayout top = new LinearLayout(this);
    top.setGravity(Gravity.CENTER_VERTICAL);
    top.setPadding(dp(4), dp(6), dp(16), dp(6));
    TextView back = text("‹", 30, Color.WHITE, false);
    back.setContentDescription("Back");
    back.setOnClickListener(v -> finish());
    top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
    LinearLayout two = new LinearLayout(this);
    two.setOrientation(LinearLayout.VERTICAL);
    name = text("", 17, Color.WHITE, true);
    line = text("", 14, SOFT, false);
    line.setMaxLines(2);
    two.addView(name);
    two.addView(line);
    top.addView(two, new LinearLayout.LayoutParams(0, -2, 1));
    root.addView(top, new LinearLayout.LayoutParams(-1, -2));
    FrameLayout middle = new FrameLayout(this);
    middle.setBackgroundColor(DARK);
    page = new GeckoView(this);
    page.coverUntilFirstPaint(DARK);
    middle.addView(page, new FrameLayout.LayoutParams(-1, -1));
    // Lies over the page: whoever only looks cannot press anything by accident.
    lid = new View(this);
    lid.setClickable(true);
    lid.setOnClickListener(v -> line.setText("You are only watching. Press Take over to do it yourself."));
    middle.addView(lid, new FrameLayout.LayoutParams(-1, -1));
    note = text("", 16, SOFT, false);
    note.setMaxLines(6);
    note.setGravity(Gravity.CENTER);
    note.setPadding(dp(28), 0, dp(28), 0);
    note.setBackgroundColor(DARK);
    middle.addView(note, new FrameLayout.LayoutParams(-1, -1));
    root.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout below = new LinearLayout(this);
    below.setPadding(dp(12), dp(8), dp(12), dp(10));
    left = button(VIOLET);
    right = button(Color.parseColor("#2A2E4A"));
    LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, dp(48), 1);
    a.setMarginEnd(dp(10));
    below.addView(left, a);
    below.addView(right, new LinearLayout.LayoutParams(0, dp(48), 1));
    root.addView(below);
    faces = new Faces(this, id -> {
      Rooms.Room r = Rooms.get(this).rooms.get(id);
      if (r != null && !id.equals(office)) enter(new Intent().putExtra("office", id).putExtra("name", r.name));
    });
    root.addView(faces, new LinearLayout.LayoutParams(-1, dp(58)));
    setContentView(root);
    enter(getIntent());
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    enter(i);
  }

  private void enter(Intent i) {
    String id = String.valueOf(i.getStringExtra("office"));
    if (!id.equals(office)) leave();
    office = id;
    seen = false;
    String n = i.getStringExtra("name");
    name.setText(n == null ? "" : n);
    look();
  }

  @Override
  protected void onStart() {
    super.onStart();
    front = true;
    look();
  }

  @Override
  protected void onStop() {
    super.onStop();
    front = false;
    // The glass is dark or shows something else; the page needs its own place to go on.
    if (stage != null) stage.hide();
    if (!isFinishing()) stage = null;
  }

  @Override
  protected void onDestroy() {
    main.removeCallbacksAndMessages(null);
    for (Stage s : new java.util.ArrayList<>(Stage.all)) if (s.taken && s.office.equals(office)) s.owner.done();
    leave();
    if (me == this) me = null;
    Web.rest();
    super.onDestroy();
  }

  private void leave() {
    if (stage != null) stage.hide();
    stage = null;
  }

  /** Something changed: another page, another word, or nothing to see any more. */
  void look() {
    if (isDestroyed()) return;
    Stage now = Stage.of(office);
    // Only those that are at work this moment, and the one that is looked at.
    List<Rooms.Room> busy = new ArrayList<>();
    for (Rooms.Room r : Rooms.get(this).rooms.values()) if (r.id.equals(office) || Stage.of(r.id) != null) busy.add(r);
    faces.show(busy, office);
    if (now != null && front && stage != now) {
      leave();
      stage = now;
      seen = true;
      now.show(page);
    }
    if (now == null) {
      note.setVisibility(View.VISIBLE);
      if (!seen) {
        note.setText("Its internet is checked, then the page opens here.");
        main.removeCallbacksAndMessages(null);
        main.postDelayed(() -> {
          if (Stage.of(office) == null) over("Nothing is running here at the moment.");
        }, 45_000);
      }
      line.setText(seen ? line.getText() : "Getting ready");
      left.setVisibility(View.GONE);
      set(right, "Close", v -> finish());
      return;
    }
    main.removeCallbacksAndMessages(null);
    note.setVisibility(View.GONE);
    line.setText(Sites.NAME.getOrDefault(now.to, "Google Drive") + ": " + (now.taken ? "you have it now" : now.text));
    lid.setVisibility(now.taken ? View.GONE : View.VISIBLE);
    left.setVisibility(View.VISIBLE);
    if (now.taken) {
      set(left, "I am done", v -> now.owner.done());
      right.setVisibility(View.GONE);
      return;
    }
    right.setVisibility(View.VISIBLE);
    if (now.post) {
      set(left, "Take over", v -> ask("Take over?", "The app presses nothing here any more. You finish the post yourself, then press \"I am done\". After that the app looks whether it is really there.", "Take over", now.owner::take));
      set(right, "Stop this post", v -> ask("Stop this post?", "If Publish was not pressed yet, nothing is posted. The other sites of this creator go on.", "Stop it", now.owner::stop));
    } else {
      left.setVisibility(View.GONE);
      set(right, "Close", v -> finish());
    }
  }

  /** The page is through; the office may go on to its next site. */
  void gone(Stage s) {
    if (s != stage && !s.office.equals(office)) {
      look();
      return;
    }
    if (s == stage) stage = null;
    if (Stage.of(office) != null) {
      look();
      return;
    }
    over(Sites.NAME.getOrDefault(s.to, "Google Drive") + " is through. If this creator has another site, it opens here in a moment.");
    main.removeCallbacksAndMessages(null);
    main.postDelayed(() -> {
      if (Stage.of(office) == null) over("This creator is through. Home says for each post whether it is confirmed.");
    }, 25_000);
  }

  private void over(String text) {
    seen = true;
    note.setText(text);
    note.setVisibility(View.VISIBLE);
    line.setText("");
    left.setVisibility(View.GONE);
    right.setVisibility(View.VISIBLE);
    set(right, "Close", v -> finish());
  }

  private void ask(String head, String text, String yes, Runnable then) {
    new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert).setTitle(head).setMessage(text).setPositiveButton(yes, (d, n) -> then.run()).setNegativeButton("Cancel", null).show();
  }

  private void set(TextView b, String text, View.OnClickListener then) {
    b.setText(text);
    b.setOnClickListener(then);
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private TextView text(String s, int size, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setMaxLines(1);
    t.setGravity(Gravity.CENTER_VERTICAL);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    return t;
  }

  private TextView button(int color) {
    TextView t = text("", 16, Color.WHITE, true);
    t.setGravity(Gravity.CENTER);
    GradientDrawable g = new GradientDrawable();
    g.setColor(color);
    g.setCornerRadius(dp(14));
    t.setBackground(g);
    return t;
  }
}
