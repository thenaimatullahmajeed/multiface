package com.naimat.multiface.save;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * What became of every post, for good: one line is added per event and none is
 * ever changed, so it survives a phone that goes off in the middle of a word.
 * The file of a video may be deleted long before its line.
 */
final class Register {
  /** Did it, or may have done it; none of these is posted again by itself. */
  static final String SHARED = "shared";
  static final String LOOK = "look";
  static final String OLD = "old";
  static final String SKIP = "skip";
  static final String SAME = "same";
  /** Taken back: it may be posted. */
  static final String OPEN = "open";
  static final String SAVED = "saved";

  record Mark(String state, long at) {}

  private final File file;
  private final Map<String, Mark> marks = new HashMap<>();
  private boolean cut;
  int changes;

  Register(File file) {
    this.file = file;
    try {
      if (file.exists()) {
        read(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        cut = file.length() > 0 && !ends();
      }
    } catch (IOException e) {
      android.util.Log.w("MultiFaceSave", "register", e);
    }
  }

  private boolean ends() throws IOException {
    try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(file, "r")) {
      f.seek(f.length() - 1);
      return f.read() == '\n';
    }
  }

  private int read(String text) throws IOException {
    int n = 0;
    try (BufferedReader r = new BufferedReader(new java.io.StringReader(text))) {
      for (String l; (l = r.readLine()) != null; ) {
        String[] p = l.split("\t");
        if (p.length != 3 || !p[2].matches("\\d{1,15}")) continue;
        Mark was = marks.get(p[0]);
        long at = Long.parseLong(p[2]);
        if (was != null && was.at > at) continue;
        marks.put(p[0], new Mark(p[1], at));
        n++;
      }
    }
    return n;
  }

  static String key(String post, String office, String to) {
    return post + "|" + office + "|" + to;
  }

  synchronized void put(String key, String state) {
    put(key, state, System.currentTimeMillis());
  }

  synchronized void put(String key, String state, long at) {
    marks.put(key, new Mark(state, at));
    changes++;
    try (FileOutputStream o = new FileOutputStream(file, true)) {
      o.write(((cut ? "\n" : "") + key + "\t" + state + "\t" + at + "\n").getBytes(StandardCharsets.UTF_8));
      o.getFD().sync();
      cut = false;
    } catch (IOException e) {
      android.util.Log.e("MultiFaceSave", "register", e);
    }
  }

  synchronized Mark get(String key) {
    Mark m = marks.get(key);
    return m == null || m.state.equals(OPEN) ? null : m;
  }

  boolean has(String key) {
    return get(key) != null;
  }

  /** What an office did with every post: `to` of the place, then the mark. */
  synchronized Map<String, Map<String, Mark>> of(String office) {
    Map<String, Map<String, Mark>> out = new HashMap<>();
    marks.forEach((k, m) -> {
      String[] p = k.split("\\|");
      if (p.length == 3 && p[1].equals(office) && !m.state.equals(OPEN)) out.computeIfAbsent(p[0], x -> new HashMap<>()).put(p[2], m);
    });
    return out;
  }

  /** Many at once, written in one go. */
  synchronized void putAll(Map<String, Mark> all) {
    if (all.isEmpty()) return;
    StringBuilder b = new StringBuilder(cut ? "\n" : "");
    all.forEach((k, m) -> b.append(k).append('\t').append(m.state).append('\t').append(m.at).append('\n'));
    marks.putAll(all);
    changes++;
    try (FileOutputStream o = new FileOutputStream(file, true)) {
      o.write(b.toString().getBytes(StandardCharsets.UTF_8));
      o.getFD().sync();
      cut = false;
    } catch (IOException e) {
      android.util.Log.e("MultiFaceSave", "register", e);
    }
  }

  synchronized int count(String state) {
    int n = 0;
    for (Mark m : marks.values()) if (m.state.equals(state)) n++;
    return n;
  }

  synchronized String text() {
    StringBuilder b = new StringBuilder();
    marks.forEach((k, m) -> b.append(k).append('\t').append(m.state).append('\t').append(m.at).append('\n'));
    return b.toString();
  }

  /** Adds an older copy; what is known here and newer stays. */
  synchronized void add(String text) throws IOException {
    read(text);
    File fresh = new File(file.getPath() + ".new");
    try (FileOutputStream o = new FileOutputStream(fresh)) {
      o.write(text().getBytes(StandardCharsets.UTF_8));
      o.getFD().sync();
    }
    if (!fresh.renameTo(file)) throw new IOException("Not kept");
    cut = false;
    changes++;
  }
}
