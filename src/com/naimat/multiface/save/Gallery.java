package com.naimat.multiface.save;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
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
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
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
    byte[] raw = Files.readAllBytes(f.toPath());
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
  static Saved save(Context c, File f, String kind, int number) throws Exception {
    boolean video = kind.equals("mp4");
    long now = System.currentTimeMillis();
    String name =
        (video ? "VID_" : "IMG_")
            + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(now))
            + (number > 0 ? "_" + number : "")
            + "." + kind;
    String mime = video ? "video/mp4" : "image/" + (kind.equals("jpg") ? "jpeg" : kind);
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

  private static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] b = new byte[64 * 1024];
    for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
  }

  /** Puts picture and sound in one file as they are, nothing is squeezed again. */
  static void join(File video, File audio, File to) throws IOException {
    MediaMuxer out = new MediaMuxer(to.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    List<MediaExtractor> in = new ArrayList<>();
    try {
      List<Integer> track = new ArrayList<>();
      for (File f : audio == null ? List.of(video) : List.of(video, audio)) {
        MediaExtractor x = new MediaExtractor();
        in.add(x);
        x.setDataSource(f.getPath());
        String kind = f == video ? "video/" : "audio/";
        int n = 0;
        while (n < x.getTrackCount()
            && !String.valueOf(x.getTrackFormat(n).getString(MediaFormat.KEY_MIME)).startsWith(kind)) n++;
        if (n == x.getTrackCount()) throw new IOException("No " + kind + " in the file");
        x.selectTrack(n);
        track.add(out.addTrack(x.getTrackFormat(n)));
      }
      out.start();
      ByteBuffer b = ByteBuffer.allocateDirect(8 * 1024 * 1024);
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      while (true) {
        // The earliest piece next, so picture and sound lie side by side.
        int next = -1;
        for (int i = 0; i < in.size(); i++) {
          long t = in.get(i).getSampleTime();
          if (t >= 0 && (next < 0 || t < in.get(next).getSampleTime())) next = i;
        }
        if (next < 0) break;
        MediaExtractor x = in.get(next);
        int size = x.readSampleData(b, 0);
        if (size < 0) break;
        boolean key = (x.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
        info.set(0, size, x.getSampleTime(), key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
        out.writeSampleData(track.get(next), b, info);
        x.advance();
      }
      out.stop();
    } catch (IllegalStateException | IllegalArgumentException e) {
      throw new IOException("Could not join picture and sound", e);
    } finally {
      for (MediaExtractor x : in) x.release();
      out.release();
    }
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
