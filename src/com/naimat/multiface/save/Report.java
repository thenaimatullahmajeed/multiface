package com.naimat.multiface.save;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** What happened in the last post: the names on Facebook's screens and a few pictures. */
final class Report {
  private static final StringBuilder text = new StringBuilder();

  private Report() {}

  private static File dir(Context c) {
    File d = new File(c.getFilesDir(), "report");
    d.mkdirs();
    return d;
  }

  static void start(Context c, Send j) {
    File[] old = dir(c).listFiles();
    if (old != null) for (File f : old) f.delete();
    synchronized (text) {
      text.setLength(0);
    }
    line("MultiFace, " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE + ", Page " + j.page());
  }

  static void line(String s) {
    synchronized (text) {
      text.append(LocalTime.now().truncatedTo(ChronoUnit.SECONDS)).append("  ").append(s).append('\n');
    }
    Log.i("MultiFacePost", s);
  }

  static void screen(List<Steps.Item> all) {
    StringBuilder b = new StringBuilder("Screen:");
    for (Steps.Item i : all) {
      b.append("\n      [").append(i.text()).append("] [").append(i.desc()).append("] [").append(i.hint()).append(']');
      if (!i.enabled()) b.append(" off");
      if (i.edit()) b.append(" box");
      if (i.checked()) b.append(" checked");
    }
    synchronized (text) {
      if (text.length() < 400_000) text.append(b).append('\n');
    }
  }

  static void picture(Context c, String name, Bitmap b) {
    try (OutputStream o = new FileOutputStream(new File(dir(c), name + ".jpg"))) {
      Bitmap soft = b.copy(Bitmap.Config.ARGB_8888, false);
      soft.compress(Bitmap.CompressFormat.JPEG, 80, o);
    } catch (IOException e) {
      line("Picture not kept");
    }
  }

  /** The buttons of a site's page, noted by a person in the office's browser. */
  static void page(Context c, String office, String page) {
    try (OutputStream o = new FileOutputStream(new File(dir(c), "page-" + office + "-" + System.currentTimeMillis() + ".txt"))) {
      o.write(page.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      line("Page not kept");
    }
  }

  /** One file in Downloads that can be sent on. */
  static Uri zip(Context c) throws IOException {
    ContentValues v = new ContentValues();
    v.put(MediaStore.MediaColumns.DISPLAY_NAME, "MultiFace-report.zip");
    v.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
    Uri u = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
    if (u == null) throw new IOException("Downloads is not there");
    try (OutputStream raw = c.getContentResolver().openOutputStream(u);
        ZipOutputStream z = new ZipOutputStream(raw)) {
      z.putNextEntry(new ZipEntry("report.txt"));
      synchronized (text) {
        z.write(text.toString().getBytes(StandardCharsets.UTF_8));
      }
      File[] all = dir(c).listFiles();
      if (all != null) {
        for (File f : all) {
          z.putNextEntry(new ZipEntry(f.getName()));
          Files.copy(f.toPath(), z);
        }
      }
    }
    return u;
  }
}
