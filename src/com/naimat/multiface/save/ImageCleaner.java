package com.naimat.multiface.save;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Takes the camera, location, app and date notes out of a picture without
 * touching its pixels. Returns null for a kind it does not know; the caller
 * then saves the picture anew, which leaves the notes behind as well.
 */
public final class ImageCleaner {
  private ImageCleaner() {}

  public static String extension(byte[] b) {
    if (b.length > 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8) return "jpg";
    if (b.length > 8 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
    if (b.length > 12 && text(b, 0, 4).equals("RIFF") && text(b, 8, 4).equals("WEBP")) {
      return "webp";
    }
    return "";
  }

  public static byte[] clean(byte[] b) {
    try {
      return switch (extension(b)) {
        case "jpg" -> jpeg(b);
        case "png" -> png(b);
        case "webp" -> webp(b);
        default -> null;
      };
    } catch (IndexOutOfBoundsException e) {
      return null;
    }
  }

  private static byte[] jpeg(byte[] b) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(b.length);
    out.write(b, 0, 2);
    int turn = 1;
    int at = 2;
    while (true) {
      if ((b[at] & 0xff) != 0xff) return null;
      int marker = b[at + 1] & 0xff;
      if (marker == 0xff) {
        at++;
        continue;
      }
      // The end. Whatever follows (a phone hides a short video there) goes.
      if (marker == 0xd9) {
        out.write(b, at, 2);
        break;
      }
      int len = ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
      int next = at + 2 + len;
      if (marker == 0xe1 && text(b, at + 4, 4).equals("Exif")) {
        turn = orientation(b, at + 10, next);
        if (turn > 1) upright(out, turn);
      }
      boolean keep =
          !(marker >= 0xe0 && marker <= 0xef || marker == 0xfe)
              || marker == 0xe0 && text(b, at + 4, 4).equals("JFIF")
              || marker == 0xe2 && text(b, at + 4, 11).equals("ICC_PROFILE")
              || marker == 0xee && text(b, at + 4, 5).equals("Adobe");
      if (keep && marker == 0xe2) out.write(colours(b, at, next, at + 18), 0, next - at);
      else if (keep) out.write(b, at, next - at);
      at = next;
      if (marker == 0xda) {
        int from = at;
        while (!((b[at] & 0xff) == 0xff && (b[at + 1] & 0xff) != 0 && !restart(b[at + 1]))) at++;
        out.write(b, from, at - from);
      }
    }
    return out.toByteArray();
  }

  /**
   * The same colours, but the profile no longer says who made it or when: its maker,
   * its program, its date and its words are emptied, its numbers stay.
   */
  private static byte[] colours(byte[] b, int from, int to, int icc) {
    byte[] out = java.util.Arrays.copyOfRange(b, from, to);
    int at = icc - from;
    if (at + 132 > out.length || out[at + 36] != 'a' || out[at + 37] != 'c' || out[at + 38] != 's' || out[at + 39] != 'p') return out;
    ByteBuffer t = ByteBuffer.wrap(out);
    // Program 4, date 24, system 40, maker and model 48 to 56, creator 80, its own number 84.
    for (int[] gone : new int[][] {{4, 8}, {24, 36}, {40, 44}, {48, 56}, {80, 100}}) for (int i = gone[0]; i < gone[1]; i++) out[at + i] = 0;
    int n = t.getInt(at + 128);
    for (int i = 0; i >= 0 && i < Math.min(n, 100) && at + 144 + i * 12 <= out.length; i++) {
      String tag = text(out, at + 132 + i * 12, 4);
      int where = t.getInt(at + 136 + i * 12);
      int size = t.getInt(at + 140 + i * 12);
      if (!Set.of("cprt", "desc", "dmnd", "dmdd", "vued", "targ", "meta", "dscm", "mmod", "calt", "tech").contains(tag)) continue;
      if (where < 128 || size < 9 || size > 1 << 20 || at + where + size > out.length) continue;
      String kind = text(out, at + where, 4);
      int skip = switch (kind) {
        case "text", "sig " -> 8;
        // The length of the words stays, so that the profile can still be read.
        case "desc" -> 12;
        case "mluc" -> 16 + 12 * Math.min(200, Math.max(0, t.getInt(at + where + 8)));
        default -> 8;
      };
      for (int k = skip; k < size; k++) out[at + where + k] = 0;
    }
    return out;
  }

  private static byte[] iccp(byte[] profile) {
    return colours(profile, 0, profile.length, 0);
  }

  private static boolean restart(byte marker) {
    int m = marker & 0xff;
    return m >= 0xd0 && m <= 0xd7;
  }

  private static int orientation(byte[] b, int tiff, int end) {
    ByteBuffer t = ByteBuffer.wrap(b, tiff, end - tiff).slice();
    t.order(t.get(0) == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    int dir = t.getInt(4);
    if (dir < 0 || dir + 2 > t.limit()) return 1;
    int n = t.getShort(dir) & 0xffff;
    for (int i = 0; i < n && dir + 2 + i * 12 + 12 <= t.limit(); i++) {
      int e = dir + 2 + i * 12;
      if ((t.getShort(e) & 0xffff) == 0x0112) return t.getShort(e + 8);
    }
    return 1;
  }

  /** Only "which way is up", so a turned photo stays the right way round. */
  private static void upright(ByteArrayOutputStream out, int turn) {
    byte[] x = {
      (byte) 0xff, (byte) 0xe1, 0, 34, 'E', 'x', 'i', 'f', 0, 0, 'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1,
      0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) turn, 0, 0, 0, 0, 0, 0
    };
    out.write(x, 0, x.length);
  }

  private static byte[] png(byte[] b) {
    Set<String> drop = Set.of("tEXt", "zTXt", "iTXt", "eXIf", "tIME");
    ByteArrayOutputStream out = new ByteArrayOutputStream(b.length);
    out.write(b, 0, 8);
    int at = 8;
    while (at < b.length) {
      int len = ByteBuffer.wrap(b).getInt(at);
      if (len < 0) return null;
      String type = text(b, at + 4, 4);
      int next = at + 12 + len;
      if (type.equals("iCCP")) iccp(b, at + 8, len, out);
      else if (!drop.contains(type)) out.write(b, at, next - at);
      at = next;
      if (type.equals("IEND")) break;
    }
    return out.toByteArray();
  }

  /** In a PNG the profile lies packed, behind a name of its own. */
  private static void iccp(byte[] b, int at, int len, ByteArrayOutputStream out) {
    int name = at;
    while (name < at + len && b[name] != 0) name++;
    try {
      ByteArrayOutputStream open = new ByteArrayOutputStream();
      try (java.util.zip.InflaterInputStream in = new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(b, name + 2, at + len - name - 2))) {
        byte[] part = new byte[8192];
        for (int n; (n = in.read(part)) > 0; ) open.write(part, 0, n);
      }
      ByteArrayOutputStream chunk = new ByteArrayOutputStream();
      chunk.write("iCCPicc".getBytes(StandardCharsets.ISO_8859_1));
      chunk.write(new byte[2]);
      try (java.util.zip.DeflaterOutputStream z = new java.util.zip.DeflaterOutputStream(chunk)) {
        z.write(iccp(open.toByteArray()));
      }
      byte[] c = chunk.toByteArray();
      java.util.zip.CRC32 sum = new java.util.zip.CRC32();
      sum.update(c);
      out.write(ByteBuffer.allocate(4).putInt(c.length - 4).array());
      out.write(c);
      out.write(ByteBuffer.allocate(4).putInt((int) sum.getValue()).array());
    } catch (java.io.IOException e) {
      // A profile that cannot be read is left out: the picture then counts as normal colours.
    }
  }

  private static byte[] webp(byte[] b) {
    ByteBuffer in = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    ByteArrayOutputStream out = new ByteArrayOutputStream(b.length);
    out.write(b, 0, 12);
    int flags = -1;
    int end = Math.min(b.length, in.getInt(4) + 8);
    for (int at = 12; at + 8 <= end; ) {
      String type = text(b, at, 4);
      int len = in.getInt(at + 4);
      if (len < 0) return null;
      int next = at + 8 + len + (len & 1);
      if (type.equals("VP8X")) flags = out.size() + 8;
      if (!type.equals("EXIF") && !type.equals("XMP ")) {
        int until = Math.min(next, b.length);
        if (type.equals("ICCP") && at + 8 + len <= until) out.write(colours(b, at, until, at + 8), 0, until - at);
        else out.write(b, at, until - at);
      }
      at = next;
    }
    byte[] r = out.toByteArray();
    if (flags > 0) r[flags] &= ~0x0c;
    ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN).putInt(4, r.length - 8);
    return r;
  }

  private static String text(byte[] b, int at, int n) {
    return at + n > b.length ? "" : new String(b, at, n, StandardCharsets.ISO_8859_1);
  }
}
