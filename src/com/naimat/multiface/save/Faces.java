package com.naimat.multiface.save;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.util.Collection;
import java.util.function.Consumer;

/** All creators in one strip: a tap on a face and the page is that of the other one. */
final class Faces extends HorizontalScrollView {
  private static final int VIOLET = Color.parseColor("#4B32C9");
  private static final int RING = Color.parseColor("#A99BFF");
  private final LinearLayout row;
  private final Consumer<String> then;
  private String shown = "";

  Faces(Activity a, Consumer<String> then) {
    super(a);
    this.then = then;
    setHorizontalScrollBarEnabled(false);
    setBackgroundColor(Color.parseColor("#14162A"));
    row = new LinearLayout(a);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(8), 0, dp(8), 0);
    addView(row, new LayoutParams(-2, -1));
  }

  /** Draws only what has changed; with a single creator there is nothing to choose. */
  void show(Collection<Rooms.Room> all, String now) {
    setVisibility(all.size() < 2 ? GONE : VISIBLE);
    StringBuilder b = new StringBuilder(now);
    for (Rooms.Room r : all) b.append('|').append(r.id).append(r.name).append(r.face);
    if (shown.contentEquals(b)) return;
    shown = b.toString();
    row.removeAllViews();
    for (Rooms.Room r : all) {
      ImageView v = new ImageView(getContext());
      v.setImageBitmap(picture(r, dp(44), r.id.equals(now)));
      v.setScaleType(ImageView.ScaleType.CENTER);
      v.setContentDescription(r.id.equals(now) ? r.name + ", open now" : r.name);
      v.setOnClickListener(x -> then.accept(r.id));
      row.addView(v, new LinearLayout.LayoutParams(dp(56), -1));
      if (r.id.equals(now)) post(() -> smoothScrollTo(Math.max(0, v.getLeft() - getWidth() / 2 + dp(28)), 0));
    }
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  static Bitmap picture(Rooms.Room r, int n, boolean ring) {
    Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(b);
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    float mid = n / 2f, wide = ring ? mid * 0.82f : mid * 0.86f;
    Bitmap own = r.face.isEmpty() ? null : BitmapFactory.decodeFile(r.face);
    if (own != null) {
      p.setShader(new android.graphics.BitmapShader(Bitmap.createScaledBitmap(own, n, n, true), android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
      c.drawCircle(mid, mid, wide, p);
      p.setShader(null);
    } else {
      p.setColor(VIOLET);
      c.drawCircle(mid, mid, wide, p);
      p.setColor(Color.WHITE);
      p.setTextSize(n * 0.4f);
      p.setTypeface(Typeface.DEFAULT_BOLD);
      p.setTextAlign(Paint.Align.CENTER);
      c.drawText(r.name.isEmpty() ? "?" : r.name.substring(0, 1).toUpperCase(java.util.Locale.ROOT), mid, n * 0.64f, p);
    }
    if (ring) {
      p.setStyle(Paint.Style.STROKE);
      p.setColor(RING);
      p.setStrokeWidth(n * 0.07f);
      c.drawCircle(mid, mid, mid - n * 0.035f, p);
    }
    return b;
  }
}
