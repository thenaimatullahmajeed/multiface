package com.naimat.multiface.save;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * When an office starts its videos: at the hours when the people of its own
 * country look, never close together, and not at the same minute as the other
 * offices. The same rule starts the real post and draws the times on the screen.
 */
public final class Day {
  /** So many days a new account is taken slowly. */
  static final int WARM = 4;
  public static final int MORNING = 1, NOON = 2, EVENING = 4, ALWAYS = 0;
  private static final int[][] PARTS = {{8 * 60, 11 * 60}, {12 * 60, 14 * 60 + 30}, {18 * 60, 22 * 60}};

  private Day() {}

  public static ZoneId zone(String name) {
    try {
      return name.isEmpty() ? ZoneId.systemDefault() : ZoneId.of(name);
    } catch (DateTimeException e) {
      return ZoneId.systemDefault();
    }
  }

  private static List<int[]> parts(int when) {
    List<int[]> out = new ArrayList<>();
    for (int i = 0; i < 3; i++) if ((when & 1 << i) != 0) out.add(PARTS[i]);
    if (out.isEmpty()) out.add(new int[] {0, 24 * 60});
    return out;
  }

  /** The starts of one day; fewer than `per` when more would stand closer than `gap` minutes. */
  public static List<Long> starts(LocalDate day, ZoneId zone, int per, int when, int gap, String office) {
    List<int[]> parts = parts(when);
    int room = 0;
    for (int[] p : parts) room += p[1] - p[0];
    for (int n = per; n > 0; n--) {
      int[] at = new int[n];
      for (int i = 0; i < n; i++) {
        double shift = (Math.floorMod((office + day + i).hashCode() * 31L, 1000L) / 1000.0 - 0.5) * 0.6;
        double pos = (i + 0.5 + shift) / n * room;
        for (int[] p : parts) {
          int long_ = p[1] - p[0];
          if (pos < long_ || p == parts.get(parts.size() - 1)) {
            at[i] = p[0] + (int) Math.min(pos, long_ - 1);
            break;
          }
          pos -= long_;
        }
      }
      int[] wish = at.clone();
      boolean ok = true;
      for (int i = 1; i < n && ok; i++) ok = (at[i] = fit(Math.max(at[i], at[i - 1] + gap), parts)) >= 0;
      if (!ok) {
        // Too late in the day: from its end backwards.
        at = wish;
        ok = true;
        for (int i = n - 2; i >= 0 && ok; i--) ok = (at[i] = back(Math.min(at[i], at[i + 1] - gap), parts)) >= 0;
      }
      if (!ok) continue;
      List<Long> out = new ArrayList<>();
      for (int m : at) out.add(day.atTime(m / 60, m % 60).atZone(zone).toInstant().toEpochMilli());
      return out;
    }
    return List.of();
  }

  /** This minute or the next one that lies in a part of the day; -1 when there is none. */
  private static int fit(int m, List<int[]> parts) {
    for (int[] p : parts) {
      if (m < p[0]) return p[0];
      if (m < p[1]) return m;
    }
    return -1;
  }

  private static int back(int m, List<int[]> parts) {
    for (int i = parts.size() - 1; i >= 0; i--) {
      int[] p = parts.get(i);
      if (m >= p[1]) return p[1] - 1;
      if (m >= p[0]) return m;
    }
    return -1;
  }

  static boolean open(long now, ZoneId zone, int when) {
    ZonedDateTime t = Instant.ofEpochMilli(now).atZone(zone);
    return fit(t.getHour() * 60 + t.getMinute(), parts(when)) == t.getHour() * 60 + t.getMinute();
  }

  static LocalDate of(long now, ZoneId zone) {
    return Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
  }

  /**
   * How long until the next video may start: 0 now, -1 not today any more.
   * `did` are the starts so far, oldest first. A new video takes the next free
   * place of the day early, a backup video waits for its minute.
   */
  public static long due(long now, ZoneId zone, int per, int when, int gap, String office, List<Long> did, boolean fresh) {
    LocalDate day = of(now, zone);
    List<Long> all = starts(day, zone, per, when, gap, office);
    int today = 0;
    long last = 0;
    for (long t : did) {
      last = Math.max(last, t);
      if (of(t, zone).equals(day)) today++;
    }
    if (today >= all.size()) return -1;
    long at = fresh ? 0 : all.get(today);
    if (last > 0) at = Math.max(at, last + gap * 60_000L);
    if (at <= now) return open(now, zone, when) ? 0 : next(now, zone, when);
    return at - now;
  }

  private static long next(long now, ZoneId zone, int when) {
    ZonedDateTime t = Instant.ofEpochMilli(now).atZone(zone);
    int m = t.getHour() * 60 + t.getMinute();
    int n = fit(m, parts(when));
    return n < 0 ? -1 : (n - m) * 60_000L;
  }

  /** The coming starts, as if all goes well. */
  public static List<Long> forecast(long now, ZoneId zone, java.util.function.LongToIntFunction per, int when, int gap, String office, List<Long> did, int fresh, int max) {
    List<Long> out = new ArrayList<>();
    List<Long> all = new ArrayList<>(did);
    long t = now;
    for (int days = 0; out.size() < max && days < 15; ) {
      long wait = due(t, zone, per.applyAsInt(t), when, gap, office, all, out.size() < fresh);
      if (wait < 0) {
        t = of(t, zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        days++;
        continue;
      }
      t += wait;
      if (wait > 0 && due(t, zone, per.applyAsInt(t), when, gap, office, all, out.size() < fresh) != 0) {
        t += 60_000;
        continue;
      }
      out.add(t);
      all.add(t);
      t += 60_000;
    }
    return out;
  }

  /** The most videos for a day: a new account gets none on its first day, then one a day for three days. Everything else is the member's own number. */
  public static int warm(long since, boolean fresh, long now, ZoneId zone) {
    int day = day(since, now, zone);
    return !fresh || day > WARM ? 99 : day == 1 ? 0 : 1;
  }

  /**
   * Which day of the account this is. The first one lasts until the day has changed here, where
   * the phone is, and then there, where its people are: nothing goes out on the day it was added.
   */
  public static int day(long since, long now, ZoneId zone) {
    if (since <= 0) return 999;
    long days = java.time.temporal.ChronoUnit.DAYS.between(second(since, zone), of(now, zone));
    return days < 0 ? 1 : (int) Math.min(998, days + 2);
  }

  private static LocalDate second(long since, ZoneId zone) {
    ZoneId here = ZoneId.systemDefault();
    long midnight = of(since, here).plusDays(1).atStartOfDay(here).toInstant().toEpochMilli();
    return of(midnight - 1, zone).plusDays(1);
  }

  /** When the slow days are over. */
  public static long full(long since, ZoneId zone) {
    return second(since, zone).plusDays(WARM - 1).atStartOfDay(zone).toInstant().toEpochMilli();
  }
}
