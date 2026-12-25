package com.naimat.multiface.save;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Who posts next, and when the rest follows. There is no timetable: every
 * place (a Page or a channel) has a line of videos, a rest after each post and
 * a number a day, and the phone does one post at a time. The same rule picks
 * the real post and draws the times on the screen.
 */
public final class Plan {
  private static final long MINUTE = 60_000L;
  /** The middle of the 1 to 2 hours between two posts of one place. */
  public static final long REST = 90 * MINUTE;

  private Plan() {}

  /** A Page or a channel, as it stands now. */
  public static final class Place {
    public final String key;
    public final List<String> line;
    public int per;
    /** Posts that were missed yesterday and are made up for today. */
    public int owed;
    public int done;
    public long next;
    public boolean held;
    /** About how long one post takes here. */
    public long takes;

    public Place(String key, List<String> line, int per, int owed, int done, long next, boolean held, long takes) {
      this.key = key;
      this.line = line;
      this.per = per;
      this.owed = owed;
      this.done = done;
      this.next = next;
      this.held = held;
      this.takes = takes;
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

  /** Yesterday's posts that did not go out: at most one more day's worth. */
  public static int owed(int per, int owed, int done, long daysAgo, boolean idle) {
    if (idle || daysAgo <= 0) return 0;
    return Math.min(per, daysAgo > 1 ? per : Math.max(0, per + owed - done));
  }

  /** When this place may post again; -1 when it cannot. */
  public static long due(Place p, long now) {
    if (p.held || p.per <= 0) return -1;
    return p.done >= p.per + p.owed ? Math.max(p.next, tomorrow(now)) : p.next;
  }

  /** The place whose turn it is: of all that may post now, the one that waits longest. */
  public static Place pick(List<Place> all, long now) {
    Place best = null;
    for (Place p : all) {
      long at = due(p, now);
      if (at < 0 || at > now || p.line.isEmpty()) continue;
      if (best == null || p.next < best.next) best = p;
    }
    return best;
  }

  /** The coming posts in their order, as if all goes well. */
  public static List<Slot> forecast(List<Place> places, long now, int max) {
    List<Place> all = new ArrayList<>();
    for (Place p : places) all.add(new Place(p.key, p.line, p.per, p.owed, p.done, p.next, p.held, p.takes));
    int[] at = new int[all.size()];
    List<Slot> out = new ArrayList<>();
    long t = now;
    long midnight = tomorrow(now);
    while (out.size() < max) {
      int best = -1;
      long when = Long.MAX_VALUE;
      for (int i = 0; i < all.size(); i++) {
        Place p = all.get(i);
        if (at[i] >= p.line.size()) continue;
        long d = due(p, t);
        if (d >= 0 && d < when) {
          best = i;
          when = d;
        }
      }
      if (best < 0) break;
      long start = Math.max(t, when);
      if (start >= midnight) {
        for (Place p : all) {
          p.done = 0;
          p.owed = 0;
        }
        t = midnight;
        midnight = tomorrow(midnight);
        continue;
      }
      Place p = all.get(best);
      out.add(new Slot(p.key, p.line.get(at[best]++), start));
      p.done++;
      t = start + p.takes;
      p.next = t + REST;
    }
    return out;
  }

  /** When a post was made, which its own number says; 0 if it does not. */
  public static long posted(String post) {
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
