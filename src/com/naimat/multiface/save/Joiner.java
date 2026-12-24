package com.naimat.multiface.save;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Puts a picture file and a sound file, as streaming sites keep them, into one
 * ordinary MP4. Every frame is copied as it is: nothing is encoded again and
 * nothing is left out (Android's own MediaMuxer loses the last frames).
 */
public final class Joiner {
  private static final int MOVIE = 1000;

  private Joiner() {}

  private static final class Sample {
    long at;
    int size;
    long time;
    int length;
    int shift;
    boolean key;
  }

  private static final class Track {
    RandomAccessFile f;
    boolean video;
    int scale;
    byte[] description;
    /** The turn of the picture, then width and height. */
    byte[] shape;
    long skip = -1;
    int length;
    int size;
    int flags;
    final List<Sample> samples = new ArrayList<>();
    /** First sample and count of each run lying together in the new file. */
    final List<int[]> chunks = new ArrayList<>();
    final List<Long> offsets = new ArrayList<>();

    long end() {
      long end = 0;
      for (Sample s : samples) end = Math.max(end, s.time + s.shift + s.length);
      return end;
    }

    long total() {
      Sample s = samples.get(samples.size() - 1);
      return s.time + s.length;
    }

    double seconds(int i) {
      return (double) samples.get(i).time / scale;
    }

    long movieTime() {
      return (end() - skip) * MOVIE / scale;
    }
  }

  public static void join(File video, File audio, File to) throws IOException {
    List<Track> tracks = new ArrayList<>();
    try {
      tracks.add(read(video, true));
      if (audio != null) tracks.add(read(audio, false));
      write(tracks, to);
    } catch (RuntimeException e) {
      throw new IOException("Unusual video file", e);
    } finally {
      for (Track t : tracks) t.f.close();
    }
  }

  // -------------------------------------------------------------- reading

  private record Box(String type, long at, long body, long end) {}

  private static List<Box> boxes(RandomAccessFile f, long from, long to) throws IOException {
    List<Box> out = new ArrayList<>();
    for (long at = from; at + 8 <= to; ) {
      ByteBuffer h = read(f, at, 8);
      long size = h.getInt() & 0xffffffffL;
      byte[] type = new byte[4];
      h.get(type);
      long body = at + 8;
      if (size == 1) {
        size = read(f, at + 8, 8).getLong();
        body += 8;
      } else if (size == 0) {
        size = to - at;
      }
      if (size < 8 || at + size > to) throw new IOException("Damaged video file");
      out.add(new Box(new String(type, StandardCharsets.ISO_8859_1), at, body, at + size));
      at += size;
    }
    return out;
  }

  private static ByteBuffer read(RandomAccessFile f, long at, long n) throws IOException {
    byte[] b = new byte[Math.toIntExact(n)];
    f.seek(at);
    f.readFully(b);
    return ByteBuffer.wrap(b);
  }

  private static Box find(RandomAccessFile f, Box in, String... path) throws IOException {
    Box at = in;
    for (String type : path) {
      Box next = null;
      for (Box b : boxes(f, at.body, at.end)) if (next == null && b.type.equals(type)) next = b;
      if (next == null) return null;
      at = next;
    }
    return at;
  }

  private static ByteBuffer body(RandomAccessFile f, Box b) throws IOException {
    if (b == null) throw new IOException("Unusual video file");
    return read(f, b.body, b.end - b.body);
  }

  private static Track read(File file, boolean video) throws IOException {
    RandomAccessFile f = new RandomAccessFile(file, "r");
    Track t = new Track();
    t.f = f;
    t.video = video;
    boolean good = false;
    try {
      for (Box b : boxes(f, 0, f.length())) {
        if (b.type.equals("moov")) header(t, b);
        else if (b.type.equals("moof")) fragment(t, b);
      }
      if (t.samples.isEmpty()) throw new IOException("No picture or sound in the file");
      long start = t.samples.get(0).time;
      long first = Long.MAX_VALUE;
      for (Sample s : t.samples) {
        s.time -= start;
        first = Math.min(first, s.time + s.shift);
      }
      if ((double) start / t.scale > 0.05) throw new IOException("Starts late");
      if (t.skip < 0) t.skip = Math.max(0, first);
      good = true;
      return t;
    } finally {
      if (!good) f.close();
    }
  }

  private static void header(Track t, Box moov) throws IOException {
    RandomAccessFile f = t.f;
    int found = 0;
    for (Box b : boxes(f, moov.body, moov.end)) if (b.type.equals("trak")) found++;
    if (found != 1) throw new IOException("More than one track");
    Box trak = find(f, moov, "trak");
    ByteBuffer kind = body(f, find(f, trak, "mdia", "hdlr"));
    if (kind.getInt(8) != (t.video ? 0x76696465 : 0x736f756e)) throw new IOException("Wrong track");
    ByteBuffer m = body(f, find(f, trak, "mdia", "mdhd"));
    t.scale = m.getInt(m.get(0) == 1 ? 20 : 12);
    Box stsd = find(f, trak, "mdia", "minf", "stbl", "stsd");
    if (stsd == null) throw new IOException("Unusual video file");
    t.description = read(f, stsd.at, stsd.end - stsd.at).array();
    Box tkhd = find(f, trak, "tkhd");
    t.shape = read(f, tkhd.end - 44, 44).array();
    Box elst = find(f, trak, "edts", "elst");
    if (elst != null) {
      ByteBuffer e = body(f, elst);
      boolean wide = e.get(0) == 1;
      for (int i = 0; i < e.getInt(4); i++) {
        long from = wide ? e.getLong(8 + i * 20 + 8) : e.getInt(8 + i * 12 + 4);
        if (from >= 0) t.skip = from;
      }
    }
    Box trex = find(f, moov, "mvex", "trex");
    if (trex != null) {
      ByteBuffer d = body(f, trex);
      t.length = d.getInt(12);
      t.size = d.getInt(16);
      t.flags = d.getInt(20);
    }
  }

  private static void fragment(Track t, Box moof) throws IOException {
    RandomAccessFile f = t.f;
    if (t.scale == 0) throw new IOException("Unusual video file");
    for (Box traf : boxes(f, moof.body, moof.end)) {
      if (!traf.type.equals("traf")) continue;
      ByteBuffer h = body(f, find(f, traf, "tfhd"));
      int has = h.getInt(0) & 0xffffff;
      h.position(8);
      long base = (has & 1) != 0 ? h.getLong() : moof.at;
      if ((has & 2) != 0) h.getInt();
      int length = (has & 8) != 0 ? h.getInt() : t.length;
      int size = (has & 0x10) != 0 ? h.getInt() : t.size;
      int flags = (has & 0x20) != 0 ? h.getInt() : t.flags;
      long time = t.samples.isEmpty() ? 0 : t.total();
      Box tfdt = find(f, traf, "tfdt");
      if (tfdt != null) {
        ByteBuffer d = body(f, tfdt);
        time = d.get(0) == 1 ? d.getLong(4) : d.getInt(4) & 0xffffffffL;
      }
      long at = base;
      for (Box run : boxes(f, traf.body, traf.end)) {
        if (!run.type.equals("trun")) continue;
        ByteBuffer r = body(f, run);
        int with = r.getInt() & 0xffffff;
        int n = r.getInt();
        if ((with & 1) != 0) at = base + r.getInt();
        int first = (with & 4) != 0 ? r.getInt() : flags;
        for (int i = 0; i < n; i++) {
          Sample s = new Sample();
          s.length = (with & 0x100) != 0 ? r.getInt() : length;
          s.size = (with & 0x200) != 0 ? r.getInt() : size;
          int own = (with & 0x400) != 0 ? r.getInt() : i == 0 ? first : flags;
          s.shift = (with & 0x800) != 0 ? r.getInt() : 0;
          s.key = (own & 0x10000) == 0;
          s.at = at;
          s.time = time;
          if (s.size < 0 || at + s.size > f.length()) throw new IOException("The file is cut short");
          at += s.size;
          time += s.length;
          t.samples.add(s);
        }
      }
    }
  }

  // -------------------------------------------------------------- writing

  private interface Fill {
    void into(DataOutputStream o) throws IOException;
  }

  private static byte[] box(String type, Fill fill) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    DataOutputStream o = new DataOutputStream(b);
    o.writeInt(0);
    o.writeBytes(type);
    fill.into(o);
    byte[] out = b.toByteArray();
    ByteBuffer.wrap(out).putInt(0, out.length);
    return out;
  }

  private static void write(List<Track> tracks, File to) throws IOException {
    // Half a second of picture, then its sound, so any player reads it evenly.
    List<Track> order = new ArrayList<>();
    int[] next = new int[tracks.size()];
    for (double until = 0.5; ; until += 0.5) {
      boolean more = false;
      for (int i = 0; i < next.length; i++) {
        Track t = tracks.get(i);
        int from = next[i];
        while (next[i] < t.samples.size() && t.seconds(next[i]) < until) next[i]++;
        if (next[i] > from) {
          t.chunks.add(new int[] {from, next[i] - from});
          order.add(t);
        }
        more |= next[i] < t.samples.size();
      }
      if (!more) break;
    }
    byte[] ftyp = box("ftyp", o -> {
      o.writeBytes("isom");
      o.writeInt(512);
      o.writeBytes("isomiso2mp41");
    });
    for (Track t : tracks) for (int[] c : t.chunks) t.offsets.add(0L);
    long at = ftyp.length + (long) moov(tracks).length + 16;
    long start = at;
    int[] done = new int[tracks.size()];
    for (Track t : order) {
      int i = tracks.indexOf(t);
      int[] c = t.chunks.get(done[i]);
      t.offsets.set(done[i]++, at);
      for (int s = c[0]; s < c[0] + c[1]; s++) at += t.samples.get(s).size;
    }
    try (RandomAccessFile out = new RandomAccessFile(to, "rw")) {
      out.setLength(0);
      out.write(ftyp);
      out.write(moov(tracks));
      out.writeInt(1);
      out.writeBytes("mdat");
      out.writeLong(at - start + 16);
      done = new int[tracks.size()];
      byte[] b = new byte[256 * 1024];
      for (Track t : order) {
        int[] c = t.chunks.get(done[tracks.indexOf(t)]++);
        for (int s = c[0]; s < c[0] + c[1]; ) {
          // Samples that already lie together are copied in one go.
          long from = t.samples.get(s).at;
          long end = from;
          while (s < c[0] + c[1] && t.samples.get(s).at == end) end += t.samples.get(s++).size;
          t.f.seek(from);
          for (long left = end - from; left > 0; ) {
            int n = t.f.read(b, 0, (int) Math.min(b.length, left));
            if (n < 0) throw new IOException("The file is cut short");
            out.write(b, 0, n);
            left -= n;
          }
        }
      }
    }
  }

  private static byte[] moov(List<Track> tracks) throws IOException {
    long longest = 0;
    for (Track t : tracks) longest = Math.max(longest, t.movieTime());
    long all = longest;
    return box("moov", o -> {
      o.write(box("mvhd", b -> {
        b.write(new byte[12]);
        b.writeInt(MOVIE);
        b.writeInt((int) all);
        b.writeInt(0x10000);
        b.writeInt(0x1000000);
        b.write(new byte[8]);
        matrix(b);
        b.write(new byte[24]);
        b.writeInt(tracks.size() + 1);
      }));
      for (int i = 0; i < tracks.size(); i++) o.write(trak(tracks.get(i), i + 1));
    });
  }

  private static void matrix(DataOutputStream o) throws IOException {
    for (int v : new int[] {0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000}) o.writeInt(v);
  }

  private static byte[] trak(Track t, int id) throws IOException {
    return box("trak", o -> {
      o.write(box("tkhd", b -> {
        b.writeInt(3);
        b.write(new byte[8]);
        b.writeInt(id);
        b.writeInt(0);
        b.writeInt((int) t.movieTime());
        b.write(new byte[12]);
        b.writeShort(t.video ? 0 : 0x100);
        b.writeShort(0);
        b.write(t.shape);
      }));
      o.write(box("edts", b -> b.write(box("elst", e -> {
        e.writeInt(0x1000000);
        e.writeInt(1);
        e.writeLong(t.movieTime());
        e.writeLong(t.skip);
        e.writeInt(0x10000);
      }))));
      o.write(box("mdia", b -> {
        b.write(box("mdhd", m -> {
          m.writeInt(0x1000000);
          m.write(new byte[16]);
          m.writeInt(t.scale);
          m.writeLong(t.total());
          m.writeInt(0x55c40000);
        }));
        b.write(box("hdlr", h -> {
          h.write(new byte[8]);
          h.writeBytes(t.video ? "vide" : "soun");
          h.write(new byte[13]);
        }));
        b.write(box("minf", m -> {
          if (t.video) m.write(box("vmhd", v -> {
            v.writeInt(1);
            v.write(new byte[8]);
          }));
          else m.write(box("smhd", v -> v.write(new byte[8])));
          m.write(box("dinf", d -> d.write(box("dref", r -> {
            r.writeInt(0);
            r.writeInt(1);
            r.write(box("url ", u -> u.writeInt(1)));
          }))));
          m.write(box("stbl", s -> tables(t, s)));
        }));
      }));
    });
  }

  private static void tables(Track t, DataOutputStream o) throws IOException {
    o.write(t.description);
    List<int[]> lengths = new ArrayList<>();
    List<int[]> shifts = new ArrayList<>();
    List<Integer> keys = new ArrayList<>();
    boolean shifted = false;
    for (int i = 0; i < t.samples.size(); i++) {
      Sample s = t.samples.get(i);
      count(lengths, s.length);
      count(shifts, s.shift);
      shifted |= s.shift != 0;
      if (s.key) keys.add(i + 1);
    }
    o.write(runs("stts", 0, lengths));
    if (shifted) o.write(runs("ctts", 0x1000000, shifts));
    if (t.video && keys.size() < t.samples.size()) {
      o.write(box("stss", b -> {
        b.writeInt(0);
        b.writeInt(keys.size());
        for (int k : keys) b.writeInt(k);
      }));
    }
    o.write(box("stsc", b -> {
      b.writeInt(0);
      b.writeInt(t.chunks.size());
      for (int i = 0; i < t.chunks.size(); i++) {
        b.writeInt(i + 1);
        b.writeInt(t.chunks.get(i)[1]);
        b.writeInt(1);
      }
    }));
    o.write(box("stsz", b -> {
      b.writeLong(0);
      b.writeInt(t.samples.size());
      for (Sample s : t.samples) b.writeInt(s.size);
    }));
    o.write(box("co64", b -> {
      b.writeInt(0);
      b.writeInt(t.offsets.size());
      for (long at : t.offsets) b.writeLong(at);
    }));
  }

  private static void count(List<int[]> runs, int value) {
    int[] last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
    if (last != null && last[1] == value) last[0]++;
    else runs.add(new int[] {1, value});
  }

  private static byte[] runs(String type, int version, List<int[]> runs) throws IOException {
    return box(type, b -> {
      b.writeInt(version);
      b.writeInt(runs.size());
      for (int[] r : runs) {
        b.writeInt(r[0]);
        b.writeInt(r[1]);
      }
    });
  }
}
