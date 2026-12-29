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
    long day = 86_400_000L;
    int[] want = {0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 3, 3, 3, 3, 3, 3, 3, 99};
    boolean ok = true;
    for (int i = 0; i < want.length; i++) ok &= Day.warm(from, true, from + i * day + 1000) == want[i];
    check("21 days of warm up: 0, 1, 2, 3", ok && Day.warm(from, false, from) == 1 && Day.warm(from, false, from + 3 * day) == 99);
    System.out.println("DAY OK");
  }
}
