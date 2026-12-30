package com.naimat.multiface.save;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/** The report for a client: one picture to look at, and the same as text with every link. */
final class Paper {
  private static final int WIDE = 1080;
  private static final int EDGE = 72;
  private static final Map<String, Integer> COLOR = Map.of("fb", 0xff2d5fb8, "yt", 0xffb32f45, "tt", 0xff14162a);
  private final JSONObject office;
  private final List<JSONObject> posts;
  private final String face;
  private final int days;

  Paper(JSONObject office, List<JSONObject> posts, String face, int days) {
    this.office = office;
    this.posts = posts;
    this.face = face;
    this.days = days;
  }

  static String day(long at) {
    return new SimpleDateFormat("d MMM", Locale.ENGLISH).format(new Date(at));
  }

  private String span() {
    long now = System.currentTimeMillis();
    return day(now - (days - 1) * Plan.DAY) + " to " + day(now);
  }

  private int count(String to) {
    int n = 0;
    for (JSONObject p : posts) if (p.optString("to").equals(to)) n++;
    return n;
  }

  String text() {
    StringBuilder b = new StringBuilder(office.optString("name")).append(", ").append(span()).append('\n');
    for (String to : Sites.ALL) {
      if (count(to) == 0) continue;
      b.append('\n').append(Sites.NAME.get(to)).append(": ").append(count(to)).append(count(to) == 1 ? " post" : " posts").append('\n');
      for (JSONObject p : posts) if (p.optString("to").equals(to)) b.append(day(p.optLong("at"))).append("  ").append(p.optString("title")).append(p.optString("link").isEmpty() ? "" : "\n" + p.optString("link")).append('\n');
    }
    return b.toString().trim();
  }

  private static TextPaint ink(float size, int color, boolean bold) {
    TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    p.setTextSize(size);
    p.setColor(color);
    p.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    return p;
  }

  private static StaticLayout lines(String s, TextPaint p, int wide, int most) {
    return StaticLayout.Builder.obtain(s, 0, s.length(), p, wide).setMaxLines(most).setEllipsize(TextUtils.TruncateAt.END).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
  }

  byte[] bytes(Context c) throws IOException {
    write(c);
    return java.nio.file.Files.readAllBytes(file(c).toPath());
  }

  private File file(Context c) throws IOException {
    return new File(Files.dir(c), "report-" + office.optString("id").replaceAll("\\W", "") + ".png");
  }

  Uri write(Context c) throws IOException {
    int most = Math.min(24, posts.size());
    int height = 640 + most * 124 + (posts.size() > most ? 80 : 0) + 60;
    Bitmap b = Bitmap.createBitmap(WIDE, height, Bitmap.Config.ARGB_8888);
    Canvas on = new Canvas(b);
    on.drawColor(0xfff5f6f8);
    Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
    white.setColor(Color.WHITE);
    Bitmap own = face.isEmpty() ? null : BitmapFactory.decodeFile(face);
    Paint round = new Paint(Paint.ANTI_ALIAS_FLAG);
    round.setColor(0xff4b32c9);
    if (own != null) {
      Bitmap fit = Bitmap.createScaledBitmap(own, 160, 160, true);
      BitmapShader s = new BitmapShader(fit, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
      android.graphics.Matrix m = new android.graphics.Matrix();
      m.setTranslate(EDGE, EDGE);
      s.setLocalMatrix(m);
      round.setShader(s);
    }
    on.drawCircle(EDGE + 80, EDGE + 80, 80, round);
    String name = office.optString("name");
    if (own == null) {
      TextPaint p = ink(72, Color.WHITE, true);
      p.setTextAlign(Paint.Align.CENTER);
      on.drawText(name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT), EDGE + 80, EDGE + 106, p);
    }
    on.save();
    on.translate(EDGE + 196, EDGE + 22);
    StaticLayout head = lines(name, ink(58, 0xff14162a, true), WIDE - 2 * EDGE - 196, 1);
    head.draw(on);
    on.translate(0, head.getHeight() + 6);
    lines(span(), ink(36, 0xff565a70, false), WIDE - 2 * EDGE - 196, 1).draw(on);
    on.restore();

    int x = EDGE;
    int box = (WIDE - 2 * EDGE - 2 * 28) / 3;
    for (String to : Sites.ALL) {
      on.drawRoundRect(x, 300, x + box, 520, 36, 36, white);
      on.drawText(String.valueOf(count(to)), x + 32, 410, ink(88, COLOR.get(to), true));
      on.drawText(Sites.NAME.get(to), x + 32, 474, ink(34, 0xff565a70, false));
      x += box + 28;
    }
    int y = 580;
    on.drawText(posts.isEmpty() ? "Nothing was posted in this time" : "What went out", EDGE, y + 14, ink(36, 0xff14162a, true));
    y += 44;
    if (most > 0) on.drawRoundRect(EDGE, y, WIDE - EDGE, y + most * 124 + 16, 36, 36, white);
    y += 8;
    for (int i = 0; i < most; i++) {
      JSONObject p = posts.get(i);
      Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
      dot.setColor(COLOR.getOrDefault(p.optString("to"), 0xff14162a));
      on.drawRoundRect(EDGE + 28, y + 26, EDGE + 100, y + 98, 20, 20, dot);
      TextPaint t = ink(28, Color.WHITE, true);
      t.setTextAlign(Paint.Align.CENTER);
      on.drawText(p.optString("to").toUpperCase(Locale.ROOT), EDGE + 64, y + 72, t);
      on.save();
      on.translate(EDGE + 128, y + 22);
      lines(p.optString("title").replace('\n', ' '), ink(34, 0xff14162a, true), WIDE - 2 * EDGE - 128 - 180, 1).draw(on);
      on.translate(0, 46);
      lines(p.optString("link").isEmpty() ? Sites.NAME.getOrDefault(p.optString("to"), "") : p.optString("link").replaceFirst("https://(www\\.)?", ""), ink(27, 0xff565a70, false), WIDE - 2 * EDGE - 128 - 40, 1).draw(on);
      on.restore();
      TextPaint d = ink(30, 0xff565a70, false);
      d.setTextAlign(Paint.Align.RIGHT);
      on.drawText(day(p.optLong("at")), WIDE - EDGE - 32, y + 56, d);
      y += 124;
    }
    if (posts.size() > most) on.drawText("and " + (posts.size() - most) + " more, all links are in the message", EDGE, y + 60, ink(32, 0xff565a70, false));
    File f = file(c);
    try (FileOutputStream o = new FileOutputStream(f)) {
      b.compress(Bitmap.CompressFormat.PNG, 100, o);
    }
    return Files.uri(f);
  }
}
