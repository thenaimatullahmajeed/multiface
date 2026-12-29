package com.naimat.multiface.save;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Cleans a downloaded file and puts it in the phone's Gallery. */
final class Gallery {
  static final String ALBUM = "MultiFace";

  record Saved(String uri, String mime, int width, int height) {}

  private Gallery() {}

  /** Takes out everything that tells the source; the file is only used after a check. */
  static String clean(File f, boolean video) throws IOException {
    if (video) {
      long now = System.currentTimeMillis() / 1000;
      Mp4Cleaner.clean(f, now);
      List<String> left = Mp4Cleaner.check(f, now);
      if (!left.isEmpty()) throw new IOException("Not clean: " + left);
      return "mp4";
    }
    byte[] raw = java.nio.file.Files.readAllBytes(f.toPath());
    byte[] out = ImageCleaner.clean(raw);
    String kind = out == null ? "" : ImageCleaner.extension(out);
    try (FileOutputStream o = new FileOutputStream(f)) {
      if (!kind.isEmpty()) {
        o.write(out);
        return kind;
      }
      Bitmap b = BitmapFactory.decodeByteArray(raw, 0, raw.length);
      if (b == null) throw new IOException("Not a picture");
      b.compress(Bitmap.CompressFormat.JPEG, 95, o);
      return "jpg";
    }
  }

  /** The name says only when it was saved, never the account or the post. */
  static Saved save(Context c, File f, String kind, int number, boolean hidden) throws Exception {
    boolean video = kind.equals("mp4");
    long now = System.currentTimeMillis();
    String name =
        (video ? "VID_" : "IMG_")
            + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(now))
            + (number > 0 ? "_" + number : "")
            + "." + kind;
    String mime = video ? "video/mp4" : "image/" + (kind.equals("jpg") ? "jpeg" : kind);
    if (hidden) {
      int[] size = size(f, video);
      File to = new File(Files.dir(c), name);
      for (int i = 2; to.exists(); i++) to = new File(Files.dir(c), name.replace(".", "-" + i + "."));
      if (!f.renameTo(to)) java.nio.file.Files.copy(f.toPath(), to.toPath());
      return new Saved(Files.uri(to).toString(), mime, size[0], size[1]);
    }
    String folder = video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES;
    if (Build.VERSION.SDK_INT < 29) return saveOld(c, f, folder, name, mime);

    ContentResolver r = c.getContentResolver();
    ContentValues v = new ContentValues();
    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
    v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
    v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder + "/" + ALBUM);
    v.put(MediaStore.MediaColumns.IS_PENDING, 1);
    Uri at =
        r.insert(
            video
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            v);
    if (at == null) throw new IOException("The Gallery did not take the file");
    try (InputStream in = new FileInputStream(f);
        OutputStream out = r.openOutputStream(at)) {
      copy(in, out);
    } catch (Exception e) {
      r.delete(at, null, null);
      throw e;
    }
    v.clear();
    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
    r.update(at, v, null, null);
    int[] size = size(f, video);
    return new Saved(at.toString(), mime, size[0], size[1]);
  }

  @SuppressWarnings("deprecation")
  private static Saved saveOld(Context c, File f, String folder, String name, String mime)
      throws Exception {
    File dir = new File(Environment.getExternalStoragePublicDirectory(folder), ALBUM);
    if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Allow storage for this app");
    File to = new File(dir, name);
    try (InputStream in = new FileInputStream(f);
        OutputStream out = new FileOutputStream(to)) {
      copy(in, out);
    }
    Uri[] at = new Uri[1];
    CountDownLatch done = new CountDownLatch(1);
    MediaScannerConnection.scanFile(
        c,
        new String[] {to.getPath()},
        new String[] {mime},
        (p, uri) -> {
          at[0] = uri;
          done.countDown();
        });
    done.await(20, TimeUnit.SECONDS);
    if (at[0] == null) throw new IOException("The Gallery did not take the file");
    int[] size = size(f, mime.startsWith("video"));
    return new Saved(at[0].toString(), mime, size[0], size[1]);
  }

  static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] b = new byte[64 * 1024];
    for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
  }

  private static int[] size(File f, boolean video) {
    if (!video) {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(f.getPath(), o);
      return new int[] {Math.max(0, o.outWidth), Math.max(0, o.outHeight)};
    }
    MediaExtractor x = new MediaExtractor();
    try {
      x.setDataSource(f.getPath());
      for (int i = 0; i < x.getTrackCount(); i++) {
        MediaFormat m = x.getTrackFormat(i);
        if (m.containsKey(MediaFormat.KEY_WIDTH)) {
          return new int[] {m.getInteger(MediaFormat.KEY_WIDTH), m.getInteger(MediaFormat.KEY_HEIGHT)};
        }
      }
    } catch (IOException e) {
      // Only a label on the screen.
    } finally {
      x.release();
    }
    return new int[] {0, 0};
  }

  /** What the video looks like and how long it is, to know it again on another site; "" if unsure. */
  static String print(File video, File thumb) {
    MediaMetadataRetriever m = new MediaMetadataRetriever();
    try {
      m.setDataSource(video.getPath());
      String ms = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
      Bitmap b = BitmapFactory.decodeFile(thumb.getPath());
      if (ms == null || b == null) return "";
      Bitmap s = Bitmap.createScaledBitmap(b, 9, 8, true);
      long hash = 0;
      int spread = 0;
      for (int y = 0; y < 8; y++) {
        for (int x = 0; x < 8; x++) {
          int d = light(s.getPixel(x, y)) - light(s.getPixel(x + 1, y));
          spread += Math.abs(d);
          hash = hash << 1 | (d > 0 ? 1 : 0);
        }
      }
      // A plain first picture looks like every other plain one.
      return spread < 200 ? "" : ms + ":" + Long.toHexString(hash);
    } catch (Exception e) {
      return "";
    } finally {
      try {
        m.release();
      } catch (IOException e) {
        // Nothing to give back.
      }
    }
  }

  /** What a picture looks like, fine enough to know it again in another size; an album also by how many it has. */
  static String look(File f, int many) {
    BitmapFactory.Options o = new BitmapFactory.Options();
    o.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(f.getPath(), o);
    o.inSampleSize = Math.max(1, Math.min(o.outWidth, o.outHeight) / 200);
    o.inJustDecodeBounds = false;
    Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
    if (b == null) return "";
    Bitmap s = Bitmap.createScaledBitmap(b, 17, 16, true);
    StringBuilder bits = new StringBuilder("p" + many + ":");
    int spread = 0;
    for (int y = 0; y < 16; y++) {
      int row = 0;
      for (int x = 0; x < 16; x++) {
        int d = light(s.getPixel(x, y)) - light(s.getPixel(x + 1, y));
        spread += Math.abs(d);
        row = row << 1 | (d > 0 ? 1 : 0);
      }
      bits.append(String.format("%04x", row));
    }
    return spread < 600 ? "" : bits.toString();
  }

  /** A picture small enough to be looked at by Groq; null if it cannot be read. */
  static byte[] small(Context c, String uri) {
    try {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(uri))) {
        BitmapFactory.decodeStream(in, null, o);
      }
      o.inSampleSize = Math.max(1, Math.max(o.outWidth, o.outHeight) / 900);
      o.inJustDecodeBounds = false;
      Bitmap b;
      try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(uri))) {
        b = BitmapFactory.decodeStream(in, null, o);
      }
      if (b == null) return null;
      float s = Math.min(1f, 900f / Math.max(b.getWidth(), b.getHeight()));
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)), Math.max(1, Math.round(b.getHeight() * s)), true).compress(Bitmap.CompressFormat.JPEG, 82, out);
      return out.toByteArray();
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /** Three scenes of a video side by side in one small picture; null if it cannot be read. */
  static byte[] scenes(Context c, String uri) {
    MediaMetadataRetriever m = new MediaMetadataRetriever();
    try {
      m.setDataSource(c, android.net.Uri.parse(uri));
      long ms = Long.parseLong(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
      Bitmap all = Bitmap.createBitmap(3 * 270, 480, Bitmap.Config.ARGB_8888);
      android.graphics.Canvas on = new android.graphics.Canvas(all);
      for (int i = 0; i < 3; i++) {
        Bitmap b = m.getFrameAtTime(ms * (1 + 3 * i) * 100, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        if (b == null) return null;
        float s = Math.min(270f / b.getWidth(), 480f / b.getHeight());
        float w = b.getWidth() * s;
        float h = b.getHeight() * s;
        float x = i * 270 + (270 - w) / 2;
        on.drawBitmap(b, null, new android.graphics.RectF(x, (480 - h) / 2, x + w, (480 + h) / 2), new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
      }
      java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
      all.compress(Bitmap.CompressFormat.JPEG, 80, o);
      return o.toByteArray();
    } catch (Exception e) {
      android.util.Log.w("MultiFaceSave", "scenes", e);
      return null;
    } finally {
      try {
        m.release();
      } catch (IOException e) {
        // Nothing to give back.
      }
    }
  }

  private static int light(int c) {
    return (((c >> 16) & 255) * 3 + ((c >> 8) & 255) * 6 + (c & 255)) / 10;
  }

  static boolean alike(String a, String b) {
    String[] x = a.split(":");
    String[] y = b.split(":");
    if (x.length != 2 || y.length != 2) return false;
    if (a.startsWith("p") || b.startsWith("p")) {
      if (!x[0].equals(y[0]) || x[1].length() != y[1].length()) return false;
      return new java.math.BigInteger(x[1], 16).xor(new java.math.BigInteger(y[1], 16)).bitCount() <= 22;
    }
    return Math.abs(Long.parseLong(x[0]) - Long.parseLong(y[0])) < 700
        && Long.bitCount(Long.parseUnsignedLong(x[1], 16) ^ Long.parseUnsignedLong(y[1], 16)) <= 7;
  }

  /** A small picture for the list; false when the file cannot be shown. */
  static boolean thumb(File f, boolean video, File to) {
    try {
      Bitmap b;
      if (video) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
          m.setDataSource(f.getPath());
          b = m.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        } finally {
          m.release();
        }
      } else {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        o.inSampleSize = Math.max(1, Math.min(o.outWidth, o.outHeight) / 480);
        o.inJustDecodeBounds = false;
        b = BitmapFactory.decodeFile(f.getPath(), o);
      }
      if (b == null) return false;
      float s = Math.min(1f, 480f / Math.min(b.getWidth(), b.getHeight()));
      Bitmap small =
          Bitmap.createScaledBitmap(
              b, Math.max(1, Math.round(b.getWidth() * s)), Math.max(1, Math.round(b.getHeight() * s)), true);
      try (FileOutputStream out = new FileOutputStream(to)) {
        return small.compress(Bitmap.CompressFormat.JPEG, 80, out);
      }
    } catch (Exception e) {
      return false;
    }
  }
}
