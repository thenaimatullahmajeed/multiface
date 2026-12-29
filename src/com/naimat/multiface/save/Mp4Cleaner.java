package com.naimat.multiface.save;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Removes everything an MP4 or MOV says about where it came from: tags,
 * location, phone, app, dates, ids, and the note that an encoder leaves inside
 * the picture stream. The picture and the sound are not touched.
 *
 * Works in place: a box that must go becomes an empty "free" box of the same
 * size, so nothing moves, no quality is lost and it takes a moment even on a
 * slow phone.
 */
public final class Mp4Cleaner {
  private static final Set<String> TOP =
      Set.of("ftyp", "moov", "mdat", "moof", "sidx", "styp", "mfra", "wide", "pdin");
  private static final Set<String> MOOV = Set.of("mvhd", "trak", "mvex", "iods");
  private static final Set<String> TRAK = Set.of("tkhd", "edts", "mdia", "tref", "tapt");
  private static final Set<String> MDIA = Set.of("mdhd", "hdlr", "minf", "elng");
  private static final Set<String> MINF =
      Set.of("vmhd", "smhd", "hmhd", "nmhd", "sthd", "gmhd", "hdlr", "dinf", "stbl");
  private static final Set<String> BAD = Set.of("udta", "meta", "uuid", "ilst", "cprt", "Xtra");
  /** Seconds between 1904 (MP4's zero) and 1970. */
  private static final long EPOCH = 2082844800L;

  private final RandomAccessFile f;
  private final long now;
  /** Null while cleaning; collects what is still there while checking. */
  private final List<String> leaks;

  private Mp4Cleaner(RandomAccessFile f, long unixSeconds, List<String> leaks) {
    this.f = f;
    this.now = unixSeconds + EPOCH;
    this.leaks = leaks;
  }

  public static void clean(File file, long unixSeconds) throws IOException {
    try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
      new Mp4Cleaner(f, unixSeconds, null).top();
    }
  }

  /** What is still in the file; empty means clean. */
  public static List<String> check(File file, long unixSeconds) throws IOException {
    List<String> leaks = new ArrayList<>();
    try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
      new Mp4Cleaner(f, unixSeconds, leaks).top();
    }
    return leaks;
  }

  private record Box(String type, long at, long body, long end) {}

  private Box box(long at, long limit) throws IOException {
    if (at + 8 > limit) return null;
    byte[] h = read(at, 8);
    long size = ByteBuffer.wrap(h).getInt() & 0xffffffffL;
    String type = new String(h, 4, 4, StandardCharsets.ISO_8859_1);
    long body = at + 8;
    if (size == 1) {
      size = ByteBuffer.wrap(read(at + 8, 8)).getLong();
      body = at + 16;
    } else if (size == 0) {
      size = limit - at;
    }
    if (size < body - at || at + size > limit) throw new IOException("Damaged video file");
    return new Box(type, at, body, at + size);
  }

  private List<Box> boxes(long from, long to) throws IOException {
    List<Box> out = new ArrayList<>();
    long at = from;
    while (at < to) {
      Box b = box(at, to);
      if (b == null) break;
      out.add(b);
      at = b.end;
    }
    return out;
  }

  private void top() throws IOException {
    boolean movie = false;
    for (Box b : boxes(0, f.length())) {
      switch (b.type) {
        case "moov" -> {
          movie = true;
          moov(b);
        }
        case "moof" -> fragment(b);
        default -> {
          if (!TOP.contains(b.type)) drop(b);
        }
      }
    }
    if (!movie) throw new IOException("Not a video file");
  }

  private void moov(Box moov) throws IOException {
    for (Box b : boxes(moov.body, moov.end)) {
      if (!MOOV.contains(b.type)) drop(b);
      else if (b.type.equals("mvhd")) times(b);
      else if (b.type.equals("trak")) trak(b);
    }
  }

  private void fragment(Box parent) throws IOException {
    for (Box b : boxes(parent.body, parent.end)) {
      if (BAD.contains(b.type)) drop(b);
      else if (b.type.equals("traf")) fragment(b);
    }
  }

  private void trak(Box trak) throws IOException {
    // A phone can store its GPS path as a track of its own.
    Box mdia = find(trak, "mdia");
    Box hdlr = mdia == null ? null : find(mdia, "hdlr");
    String kind =
        hdlr == null ? "" : new String(read(hdlr.body + 8, 4), StandardCharsets.ISO_8859_1);
    if (!kind.equals("vide") && !kind.equals("soun")) {
      if (leaks == null && mdia != null) wipeSamples(mdia);
      drop(trak);
      return;
    }
    if (kind.equals("vide")) notes(mdia);
    for (Box b : boxes(trak.body, trak.end)) {
      if (!TRAK.contains(b.type)) drop(b);
      else if (b.type.equals("tkhd")) times(b);
      else if (b.type.equals("mdia")) mdia(b);
    }
  }

  private void mdia(Box mdia) throws IOException {
    for (Box b : boxes(mdia.body, mdia.end)) {
      if (!MDIA.contains(b.type)) drop(b);
      else if (b.type.equals("mdhd")) times(b);
      else if (b.type.equals("hdlr")) blank(b.body + 24, b.end, "track name");
      else if (b.type.equals("minf")) minf(b);
    }
  }

  private void minf(Box minf) throws IOException {
    for (Box b : boxes(minf.body, minf.end)) {
      if (!MINF.contains(b.type)) drop(b);
      else if (b.type.equals("hdlr")) blank(b.body + 24, b.end, "track name");
      else if (b.type.equals("stbl")) {
        for (Box s : boxes(b.body, b.end)) {
          if (BAD.contains(s.type)) drop(s);
          else if (s.type.equals("stsd")) encoderName(s);
        }
      }
    }
  }

  /** The 4 letters of a maker and the 32 where an encoder writes its name. */
  private void encoderName(Box stsd) throws IOException {
    for (Box e : boxes(stsd.body + 8, stsd.end)) {
      if (e.end - e.body >= 28) blank(e.body + 12, e.body + 16, "maker");
      boolean video =
          Set.of("avc1", "avc3", "hvc1", "hev1", "vp09", "av01", "mp4v").contains(e.type);
      if (video && e.end - e.body >= 78) blank(e.body + 42, e.body + 74, "encoder name");
    }
  }

  private interface Part {
    void at(long from, long to) throws IOException;
  }

  private void wipeSamples(Box mdia) throws IOException {
    samples(mdia, this::zero);
  }

  /** x264 and others write their name and settings between the pictures; every such note becomes filler. */
  private void notes(Box mdia) throws IOException {
    Box minf = find(mdia, "minf");
    Box stbl = minf == null ? null : find(minf, "stbl");
    Box stsd = stbl == null ? null : find(stbl, "stsd");
    List<Box> kinds = stsd == null ? List.of() : boxes(stsd.body + 8, stsd.end);
    if (kinds.isEmpty()) return;
    Box kind = kinds.get(0);
    boolean hevc = Set.of("hvc1", "hev1").contains(kind.type);
    if (!hevc && !Set.of("avc1", "avc3").contains(kind.type)) return;
    Box setup = null;
    for (Box b : boxes(kind.body + 78, kind.end)) if (b.type.equals(hevc ? "hvcC" : "avcC")) setup = b;
    if (setup == null) return;
    int wide = (read(setup.body + (hevc ? 21 : 4), 1)[0] & 3) + 1;
    if (hevc) {
      // The setup of this kind may hold a copy of the note.
      byte[] b = read(setup.body, (int) (setup.end - setup.body));
      int at = 23;
      for (int kinds_ = b.length > 22 ? b[22] & 0xff : 0; kinds_ > 0 && at + 3 <= b.length; kinds_--) {
        int type = b[at] & 63;
        int n = (b[at + 1] & 0xff) << 8 | b[at + 2] & 0xff;
        at += 3;
        for (; n > 0 && at + 2 <= b.length; n--) {
          int size = (b[at] & 0xff) << 8 | b[at + 1] & 0xff;
          if (at + 2 + size > b.length) return;
          if (type == 39 || type == 40) note(setup.body + at + 2, size, true);
          at += 2 + size;
        }
      }
    }
    samples(mdia, (from, to) -> {
      for (long at = from; at + wide < to; ) {
        byte[] head = read(at, (int) Math.min(wide + 2, to - at));
        long size = 0;
        for (int i = 0; i < wide; i++) size = size << 8 | head[i] & 0xff;
        long body = at + wide;
        if (size < 2 || body + size > to || head.length < wide + 2) return;
        int type = hevc ? head[wide] >> 1 & 63 : head[wide] & 31;
        if (hevc ? type == 39 || type == 40 : type == 6) note(body, (int) size, hevc);
        at = body + size;
      }
    });
  }

  /** One unit of notes: only the free text of an encoder goes, what a player needs stays. */
  private void note(long at, int size, boolean hevc) throws IOException {
    if (size > 1 << 20) return;
    byte[] b = read(at, size);
    int head = hevc ? 2 : 1;
    // The bytes as they are meant, each with its place; a 3 after two zeros is only a guard.
    int[] place = new int[size];
    int n = 0;
    for (int i = head, zeros = 0; i < size; i++) {
      if (zeros >= 2 && b[i] == 3) {
        zeros = 0;
        continue;
      }
      zeros = b[i] == 0 ? zeros + 1 : 0;
      place[n++] = i;
    }
    boolean free = false;
    boolean other = false;
    byte[] now = b.clone();
    for (int p = 0; p + 2 < n && (b[place[p]] & 0xff) != 0x80; ) {
      int type = 0;
      while (p < n && b[place[p]] == -1) {
        type += 255;
        p++;
      }
      if (p >= n) return;
      type += b[place[p++]] & 0xff;
      int length = 0;
      while (p < n && b[place[p]] == -1) {
        length += 255;
        p++;
      }
      if (p >= n) return;
      length += b[place[p++]] & 0xff;
      if (p + length > n) return;
      if (type == 5) {
        for (int i = 0; i < length; i++) {
          // Two zeros before a guard stay, or the unit could not be read any more.
          boolean stays = p + i + 1 < n && place[p + i + 1] - place[p + i] == 2 || p + i + 2 < n && place[p + i + 2] - place[p + i + 1] == 2;
          if (stays || b[place[p + i]] == -1) continue;
          free = true;
          now[place[p + i]] = -1;
        }
      } else other = true;
      p += length;
    }
    if (!free) return;
    if (leaks != null) {
      leaks.add("encoder note");
      return;
    }
    if (!other) {
      // Nothing else in it: the whole unit becomes filler, which every player passes over.
      java.util.Arrays.fill(now, (byte) 0xff);
      if (hevc) {
        now[0] = (byte) (b[0] & 0x81 | 38 << 1);
        now[1] = b[1];
      } else now[0] = 12;
      now[size - 1] = (byte) 0x80;
    }
    f.seek(at);
    f.write(now);
  }

  /** Every single picture or sound of a track, where it lies in the file. */
  private void samples(Box mdia, Part part) throws IOException {
    Box minf = find(mdia, "minf");
    Box stbl = minf == null ? null : find(minf, "stbl");
    if (stbl == null) return;
    Box stsz = find(stbl, "stsz");
    Box stsc = find(stbl, "stsc");
    Box stco = find(stbl, "stco");
    boolean wide = stco == null;
    if (wide) stco = find(stbl, "co64");
    if (stsz == null || stsc == null || stco == null) return;
    ByteBuffer size = ByteBuffer.wrap(read(stsz.body, (int) (stsz.end - stsz.body)));
    ByteBuffer runs = ByteBuffer.wrap(read(stsc.body, (int) (stsc.end - stsc.body)));
    ByteBuffer at = ByteBuffer.wrap(read(stco.body, (int) (stco.end - stco.body)));
    int fixed = size.getInt(4);
    int samples = size.getInt(8);
    int runCount = runs.getInt(4);
    int chunks = at.getInt(4);
    int sample = 0;
    int run = 0;
    for (int c = 0; c < chunks && sample < samples; c++) {
      while (run + 1 < runCount && runs.getInt(8 + (run + 1) * 12) <= c + 1) run++;
      int per = runCount == 0 ? 0 : runs.getInt(8 + run * 12 + 4);
      long offset = wide ? at.getLong(8 + c * 8) : at.getInt(8 + c * 4) & 0xffffffffL;
      for (int i = 0; i < per && sample < samples; i++, sample++) {
        long bytes = fixed != 0 ? fixed : size.getInt(12 + sample * 4) & 0xffffffffL;
        if (offset >= 0 && offset + bytes <= f.length()) part.at(offset, offset + bytes);
        offset += bytes;
      }
    }
  }

  private Box find(Box parent, String type) throws IOException {
    for (Box b : boxes(parent.body, parent.end)) if (b.type.equals(type)) return b;
    return null;
  }

  private void drop(Box b) throws IOException {
    boolean empty = b.type.equals("free") || b.type.equals("skip");
    if (leaks != null) {
      if (!empty) leaks.add(b.type);
      else if (!isZero(b.body, b.end)) leaks.add("hidden data");
      return;
    }
    if (!empty) {
      f.seek(b.at + 4);
      f.write("free".getBytes(StandardCharsets.ISO_8859_1));
    }
    zero(b.body, b.end);
  }

  /** The created and changed dates become the moment of saving. */
  private void times(Box b) throws IOException {
    boolean wide = read(b.body, 1)[0] == 1;
    int each = wide ? 8 : 4;
    ByteBuffer t = ByteBuffer.allocate(each * 2);
    for (int i = 0; i < 2; i++) {
      if (wide) t.putLong(now);
      else t.putInt((int) now);
    }
    if (leaks != null) {
      if (!java.util.Arrays.equals(read(b.body + 4, each * 2), t.array())) leaks.add("date");
      return;
    }
    f.seek(b.body + 4);
    f.write(t.array());
  }

  private void blank(long from, long to, String what) throws IOException {
    if (from >= to) return;
    if (leaks == null) zero(from, to);
    else if (!isZero(from, to)) leaks.add(what);
  }

  private byte[] read(long at, int n) throws IOException {
    byte[] b = new byte[n];
    f.seek(at);
    f.readFully(b);
    return b;
  }

  private void zero(long from, long to) throws IOException {
    byte[] z = new byte[(int) Math.min(65536, Math.max(0, to - from))];
    f.seek(from);
    for (long left = to - from; left > 0; left -= z.length) {
      f.write(z, 0, (int) Math.min(z.length, left));
    }
  }

  private boolean isZero(long from, long to) throws IOException {
    for (long at = from; at < to; at += 65536) {
      for (byte b : read(at, (int) Math.min(65536, to - at))) if (b != 0) return false;
    }
    return true;
  }
}
