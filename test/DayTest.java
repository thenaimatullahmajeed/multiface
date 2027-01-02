import com.naimat.multiface.save.Day;
import java.time.*;
import java.util.*;

/** The day plan of an office: inside the hours of its country, with its distance, and every video once. */
public class DayTest {
  static void check(String what, boolean ok) {
    System.out.println((ok ? "ok   " : "FAIL ") + what);
    if (!ok) System.exit(1);
  }

  public static void main(String[] a) {
    ZoneId z = ZoneId.of("Europe/Vienna");
    int few = 0;
    for (int when = 1; when < 8; when++) for (int per = 1; per <= 6; per++) for (int d = 0; d < 400; d++) {
      List<Long> s = Day.starts(LocalDate.of(2026, 12, 1).plusDays(d), z, per, when, 120, "o" + d % 7);
      if (s.isEmpty() || s.size() > per) check("a day has starts: " + when + " " + per + " " + s, false);
      if (when == 7 && s.size() < Math.min(per, 4)) few++;
      for (int i = 0; i < s.size(); i++) {
        ZonedDateTime t = Instant.ofEpochMilli(s.get(i)).atZone(z);
        int m = t.getHour() * 60 + t.getMinute();
        boolean in = (when & 1) != 0 && m >= 480 && m < 660 || (when & 2) != 0 && m >= 720 && m < 870 || (when & 4) != 0 && m >= 1080 && m < 1320;
        if (!in) check("inside its hours: " + t + " " + when, false);
        if (i > 0 && s.get(i) - s.get(i - 1) < 120 * 60_000L) check("2 hours apart: " + s, false);
      }
    }
    check("400 days in every pattern: inside the hours, 2 hours apart", few == 0);
    Set<Long> minutes = new HashSet<>();
    for (int i = 0; i < 20; i++) minutes.add(Day.starts(LocalDate.of(2026, 12, 29), z, 1, 1, 120, "o" + i).get(0) / 60_000);
    check("20 offices do not start in one minute: " + minutes.size(), minutes.size() > 12);
    // A whole month, minute by minute, as the app does it.
    List<Long> did = new ArrayList<>();
    long from = LocalDate.of(2026, 12, 29).atStartOfDay(z).toInstant().toEpochMilli();
    for (long t = from; t < from + 30 * 86_400_000L; t += 60_000) {
      List<Long> last = did.subList(Math.max(0, did.size() - 12), did.size());
      if (Day.due(t, z, 4, 7, 120, "o1", last, false) == 0) did.add(t);
    }
    check("30 days, 4 a day: " + did.size(), did.size() == 120);
    List<Long> f = Day.forecast(from, z, t -> 4, 7, 120, "o1", List.of(), 0, 40);
    int same = 0;
    for (int i = 0; i < 40; i++) if (Math.abs(f.get(i) - did.get(i)) < 120_000) same++;
    check("the screen shows the same times: " + same + " of 40", same == 40);
    long noon = from + 12 * 3_600_000L + 60_000;
    check("a new video goes at once inside the hours", Day.due(noon, z, 2, 7, 120, "o1", List.of(), true) == 0);
    check("but not at night", Day.due(from + 3_600_000L, z, 2, 7, 120, "o1", List.of(), true) == 7 * 3_600_000L);
    check("and not right after another one", Day.due(noon, z, 3, 7, 120, "o1", List.of(noon - 600_000), true) > 0);
    check("a full day waits for tomorrow", Day.due(noon, z, 1, 7, 120, "o1", List.of(noon - 7_200_000), true) == -1);
    // A new account: nothing on the day it was added, one a day for three days, then the own number.
    ZoneId was = ZoneId.systemDefault();
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Karachi"));
    long added = java.time.ZonedDateTime.of(2026, 12, 30, 9, 0, 0, 0, ZoneId.of("Asia/Karachi")).toInstant().toEpochMilli(), hour = 3_600_000L;
    for (String where : new String[] {"America/New_York", "Europe/Berlin", "Asia/Karachi", "Asia/Tokyo", "America/Los_Angeles"}) {
      ZoneId there = ZoneId.of(where);
      StringBuilder seen = new StringBuilder();
      int last = -1;
      boolean today = true;
      for (long t = added; t < added + 7 * 24 * hour; t += hour) {
        int n = Day.warm(added, true, t, there);
        if (t < added + 15 * hour) today &= n == 0;
        if (n != last) seen.append(n).append(' ');
        last = n;
      }
      check(where + ": nothing on the day it was added here, then " + seen, today && seen.toString().equals("0 1 99 "));
      check(where + ": three whole days with one", Day.full(added, there) - Day.full(added, there) % hour - (added + 15 * hour) >= 3 * 24 * hour && Day.warm(added, true, Day.full(added, there), there) == 99 && Day.warm(added, true, Day.full(added, there) - 1, there) == 1);
      List<Long> plan = Day.forecast(added, there, t -> Math.min(2, Day.warm(added, true, t, there)), 7, 120, "o1", List.of(), 0, 7);
      int[] per = new int[8];
      for (long t : plan) per[Day.day(added, t, there)]++;
      check(where + ": the plan has 0, 1, 1, 1, then 2 a day " + java.util.Arrays.toString(per), per[1] == 0 && per[2] == 1 && per[3] == 1 && per[4] == 1 && per[5] == 2);
    }
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(was));
    check("a used account has its own number at once", Day.warm(added, false, added, z) == 99);
    System.out.println("DAY OK");
  }
}
