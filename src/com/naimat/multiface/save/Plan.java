package com.naimat.multiface.save;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Who posts next, and when the rest follows. There is no timetable. All posts of
 * a day share its 24 hours: 20 posts are 72 minutes apart, 4 are 6 hours apart.
 * Every place (a Page or a channel) gets its own share of them, and a new video
 * goes before the rest. The same rule picks the real post and draws the times on
 * the screen.
 */
public final class Plan {
  public static final long HOUR = 3_600_000L;
  public static final long DAY = 24 * HOUR;

  private Plan() {}

  /** A Page or a channel, as it stands now. */
  public static final class Place {
    public final String key;
    public final List<String> line;
    /** So many at the head of the line are new ones, not backup. */
    public int fresh;
    public final int per;
    /** The last post here, and when its next one is due; 0 if there was none. */
    public long last;
    public long next;
    /** Not before this time: after a failure, or when the site's own limit is reached. */
    public long wait;
    public boolean held;
    /** About how long one post takes here. */
    public final long takes;

    public Place(String key, List<String> line, int fresh, int per, long last, long next, long wait, boolean held, long takes) {
      this.key = key;
      this.line = line;
      this.fresh = fresh;
      this.per = per;
      this.last = last;
      this.next = next;
      this.wait = wait;
      this.held = held;
      this.takes = takes;
    }

    long share() {
      return DAY / Math.max(1, per);
    }

    /** Its regular time, without a new video. */
    long turn() {
      return last > 0 ? Math.min(next, last + share()) : next;
    }

    /** One post went out at `at`: the next one keeps its share of the day, also if this one was early or late. */
    public void posted(long at) {
      next = Math.max(turn() <= 0 ? at : turn(), at - DAY) + share();
      last = at;
    }

    Place copy() {
      return new Place(key, line, fresh, per, last, next, wait, held, takes);
    }
  }

  public record Slot(String key, String video, long at) {}

  public static long day(long at) {
    return Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay();
  }

  public static long tomorrow(long at) {
    return Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().plusDays(1)
        .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
  }

  /** When this place wants to post again; -1 when it cannot. */
  public static long due(Place p) {
    if (p.held || p.per <= 0) return -1;
    long at = Math.max(0, p.turn());
    if (p.last > 0) {
      if (p.fresh > 0) at = Math.min(at, p.last + HOUR);
      // Two posts of one Page are never closer than an hour.
      at = Math.max(at, p.last + HOUR);
    } else if (p.fresh > 0) at = 0;
    return Math.max(at, p.wait);
  }

  /** Between two posts of the phone: the day, shared by its posts and by those that were missed. */
  public static long gap(List<Place> all, long now) {
    int n = 0;
    for (Place p : all) {
      if (p.held || p.per <= 0) continue;
      n += p.per;
      long late = p.turn() <= 0 ? 0 : now - p.turn();
      if (late > 0 && !p.line.isEmpty()) n += (int) Math.min(p.per, late / p.share());
    }
    return n == 0 ? DAY : DAY / n;
  }

  /** Whose turn it is: a new video first, else the place that waits longest. */
  public static Place pick(List<Place> all, long now) {
    Place best = null;
    long rank = 0;
    for (Place p : all) {
      long at = due(p);
      if (at < 0 || at > now || p.line.isEmpty()) continue;
      long r = p.fresh > 0 ? at - Long.MAX_VALUE / 2 : at;
      if (best == null || r < rank) {
        best = p;
        rank = r;
      }
    }
    return best;
  }

  /** The coming posts in their order, as if all goes well. `last` is when the phone posted last. */
  public static List<Slot> forecast(List<Place> places, long now, long last, int max) {
    List<Place> all = new ArrayList<>();
    for (Place p : places) all.add(p.copy());
    int[] at = new int[all.size()];
    List<Slot> out = new ArrayList<>();
    long t = now;
    while (out.size() < max) {
      long first = Long.MAX_VALUE;
      List<Place> open = new ArrayList<>();
      for (int i = 0; i < all.size(); i++) {
        long d = due(all.get(i));
        if (d < 0 || at[i] >= all.get(i).line.size()) continue;
        open.add(all.get(i));
        first = Math.min(first, d);
      }
      if (open.isEmpty()) break;
      t = Math.max(Math.max(t, first), last > 0 ? last + gap(all, t) : 0);
      Place p = pick(open, t);
      if (p == null) break;
      int i = all.indexOf(p);
      out.add(new Slot(p.key, p.line.get(at[i]++), t));
      p.posted(t);
      if (p.fresh > 0) p.fresh--;
      last = t;
      t += p.takes;
    }
    return out;
  }

  /** Files of shared folders with the time they were seen first. */
  static final java.util.Map<String, Long> SEEN = new java.util.concurrent.ConcurrentHashMap<>();

  /** When a post was made, which its own number says; 0 if it does not. */
  public static long posted(String post) {
    if (post.startsWith("drive:")) return SEEN.getOrDefault(post, 0L);
    String code = post.substring(post.indexOf(':') + 1);
    try {
      if (post.startsWith(Links.TT)) return (Long.parseLong(code) >>> 32) * 1000;
      if (!post.startsWith(Links.IG) || code.length() < 10) return 0;
      long id = 0;
      for (char c : code.substring(0, Math.min(11, code.length())).toCharArray()) {
        id = id * 64 + "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".indexOf(c);
      }
      return (id >>> 23) + 1314220021721L;
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
