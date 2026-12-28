import com.naimat.multiface.save.Captions;
import com.naimat.multiface.save.Plan;
import com.naimat.multiface.save.ImageCleaner;
import com.naimat.multiface.save.Joiner;
import com.naimat.multiface.save.Links;
import com.naimat.multiface.save.Mp4Cleaner;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Plain checks of the parts that need no phone; run by test/core.sh. */
public class CoreTest {
  static void is(String what, Object got, Object want) {
    if (!got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    System.out.println("ok   " + what);
  }

  public static void main(String[] a) throws Exception {
    if (a[0].equals("mp4")) {
      long now = Long.parseLong(a[2]);
      File f = new File(a[1]);
      if (Mp4Cleaner.check(f, now).isEmpty()) throw new AssertionError("nothing to clean in " + f);
      Mp4Cleaner.clean(f, now);
      is("nothing left in " + f.getName(), Mp4Cleaner.check(f, now), List.of());
      return;
    }
    if (a[0].equals("join")) {
      Joiner.join(new File(a[1]), a[2].isEmpty() ? null : new File(a[2]), new File(a[3]));
      return;
    }
    if (a[0].equals("image")) {
      Path p = Path.of(a[1]);
      byte[] out = ImageCleaner.clean(Files.readAllBytes(p));
      Files.write(Path.of(a[2]), out);
      return;
    }
    Links.Post ig = new Links.Post(Links.IG, "DAbcdef1234", "https://www.instagram.com/p/DAbcdef1234/");
    is("reel link", Links.find("https://www.instagram.com/reel/DAbcdef1234/?igsh=abc=="), List.of(ig));
    is("name in link", Links.find("instagram.com/office/reel/DAbcdef1234"), List.of(ig));
    is("message", Links.find("Dekho: https://www.instagram.com/p/DAbcdef1234/. Shukriya"), List.of(ig));
    is("same twice", Links.find("https://instagram.com/p/DAbcdef1234 https://instagram.com/reel/DAbcdef1234").size(), 1);
    is("share link", Links.find("https://www.instagram.com/share/reel/BAx1").get(0).code(), "");
    is("tiktok", Links.find("https://www.tiktok.com/@office.x/video/7301234567890123456?lang=en").get(0).id(), "tiktok:7301234567890123456");
    is("tiktok photo", Links.find("https://www.tiktok.com/@o/photo/7301234567890123456").size(), 1);
    is("tiktok short", Links.find("https://vt.tiktok.com/ZSabc12/").get(0).site(), "tiktok");
    is("profile is no post", Links.find("https://www.instagram.com/office/").size(), 0);
    is("look-alike", Links.find("https://eviltiktok.com/@a/video/7301234567890123456").size(), 0);
    is("other site", Links.find("https://example.com/instagram.com.html").size(), 0);
    is("file server", Links.isFileServer("tiktok", "v16-webapp-prime.tiktok.com"), true);
    is("wrong server", Links.isFileServer("instagram", "evilfbcdn.net"), false);
    is("account link", Links.account("https://www.tiktok.com/@Office_X?lang=en", "instagram"), "tiktok:office_x");
    is("account name", Links.account(" @ScholarshipPost ", "instagram"), "instagram:scholarshippost");
    is("no account", Links.account("two words", "instagram"), "");
    String c = "Fully funded scholarship in Turkey 2027! @someone\n\nApply now, link in bio #Turkey #fyp #turkey #study";
    is("title", Captions.title(c, 90), "Fully funded scholarship in Turkey 2027!");
    is("hashtags", Captions.hashtags(c), List.of("#Turkey", "#study"));
    is("description", Captions.description(c), "Fully funded scholarship in Turkey 2027!");
    String promo = "Warm lights for your stairs. DM for price! In collab with @lightco & @brand.pk\nFollow us for more #homedecor\nCall +92 300 1234567 www.shop.com";
    is("no shop, no handle, no number", Captions.clean(promo), "Warm lights for your stairs.\n#homedecor");
    is("it was dirty", Captions.dirty(promo) && !Captions.dirty(Captions.clean(promo)), true);
    is("a date is no phone number", Captions.dirty("Apply before 20 February 2027, 100 seats"), false);
    is("paid stays paid", Captions.paid("New lamp #ad") && !Captions.paid("#adventure"), true);
    long now = 1798200000000L;
    is("an address tells the day", new java.util.Date(Plan.posted("tiktok:7301234567890123456")).getTime() / 86400000, 19675L);
    plan(now);
    is("urdu tag", Captions.tags(List.of("#اسکالرشپ", "a b!"), 5), List.of("#اسکالرشپ", "#ab"));
    is("cut at a word", Captions.title("one two three four five", 12), "one two");
    is("no caption, or only pictures or a shop's words", Captions.wordless("") && Captions.wordless("\uD83D\uDD25\u2764\uFE0F") && Captions.wordless("DM for price @shop.pk") && !Captions.wordless("Lamp"), true);
    is("only the emojis", Captions.emojis("Sure: \uD83D\uDC20, 2 \uD83C\uDF0A!\uD83D\uDD25\uD83D\uDD25", 3), "\uD83D\uDC20\uD83C\uDF0A\uD83D\uDD25");
    is("empty", Captions.title("", 90), "");
    is("not an mp4", Links.find(null).size(), 0);
  }

  static Plan.Place place(String k, int videos, int fresh, int per) {
    return new Plan.Place(k, java.util.Collections.nCopies(videos, "v"), fresh, per, 0, 0, 0, false, 240000);
  }

  /** The rule that has to hold for years: a day is shared fairly, whatever happens. */
  static void plan(long now) {
    long H = Plan.HOUR, D = Plan.DAY;
    for (int[] n : new int[][] {{1, 2}, {4, 2}, {10, 2}, {60, 2}, {8, 5}, {2, 20}}) {
      java.util.List<Plan.Place> all = new java.util.ArrayList<>();
      for (int i = 0; i < n[0]; i++) all.add(place("p" + i, n[1] * 9, 0, n[1]));
      java.util.List<Plan.Slot> s = Plan.forecast(all, now, 0, 100000);
      java.util.Map<String, Long> last = new java.util.HashMap<>();
      java.util.Map<String, Integer> count = new java.util.HashMap<>();
      long before = 0;
      int[] byHour = new int[24];
      long want = D / (n[0] * n[1]);
      for (Plan.Slot x : s) {
        if (before > 0 && Math.abs(x.at() - before - want) > 60000) throw new AssertionError("not evenly: " + (x.at() - before) / 60000 + " min, want " + want / 60000);
        if (last.containsKey(x.key()) && x.at() - last.get(x.key()) < H) throw new AssertionError("one Page twice within an hour");
        if (x.at() < now + 7 * D) count.merge(x.key(), 1, Integer::sum);
        byHour[(int) ((x.at() - now) / H % 24)]++;
        before = x.at();
        last.put(x.key(), x.at());
      }
      for (int c : count.values()) if (Math.abs(c - 7 * n[1]) > 1) throw new AssertionError("not its share: " + c);
      is(n[0] + " places, " + n[1] + " a day: one every " + want / 60000 + " min, each its share", count.size(), n[0]);
    }
    // A new video goes first, but not within an hour of the last one there.
    java.util.List<Plan.Place> two = new java.util.ArrayList<>(List.of(place("old", 5, 0, 2), place("new", 5, 1, 2)));
    two.get(1).last = now - H / 2;
    two.get(1).next = now + 11 * H;
    is("new, but posted half an hour ago: the other goes", Plan.pick(two, now).key, "old");
    is("an hour later the new one goes first", Plan.pick(two, now + H).key, "new");
    two.get(1).posted(now + H);
    is("its share of the day stays", two.get(1).next, now + 23 * H);
    // The phone was off for 10 hours: all is made up for, closer together, never in a heap.
    java.util.List<Plan.Place> off = new java.util.ArrayList<>();
    for (int i = 0; i < 10; i++) off.add(new Plan.Place("p" + i, java.util.Collections.nCopies(30, "v"), 0, 2, now - 22 * H - i * 72 * 60000L, now - 10 * H - i * 72 * 60000L, 0, false, 240000));
    java.util.List<Plan.Slot> s = Plan.forecast(off, now, now - 10 * H, 60);
    for (int i = 1; i < s.size(); i++) if (s.get(i).at() - s.get(i - 1).at() < 35 * 60000) throw new AssertionError("a heap after the pause");
    int day = 0;
    for (Plan.Slot x : s) if (x.at() < now + 2 * D) day++;
    is("missed posts are made up for: " + day + " in 2 days instead of 40", day >= 44 && day <= 60, true);
    // One that failed waits; one without videos takes no turn.
    Plan.Place w = place("w", 3, 1, 2);
    w.wait = now + 20 * 60000;
    is("after a failure it waits", Plan.pick(List.of(w, place("x", 0, 0, 2)), now) == null, true);
    is("nothing to post is no post", Plan.forecast(List.of(place("x", 0, 0, 2)), now, 0, 9).size(), 0);
    // A year: 60 places, a new video every day on half of them, and the phone off for 5 hours each week.
    java.util.Random r = new java.util.Random(7);
    java.util.List<Plan.Place> all = new java.util.ArrayList<>();
    for (int i = 0; i < 60; i++) all.add(new Plan.Place("p" + i, java.util.List.of("v"), 0, 2, 0, 0, 0, false, i % 2 == 0 ? 240000 : 660000));
    long t = now, last = 0;
    int[] made = new int[60];
    long[] came = new long[60];
    java.util.List<Long> waits = new java.util.ArrayList<>();
    while (t < now + 365 * D) {
      if (r.nextInt(10080) == 0) t += 5 * H;
      for (int i = 0; i < 30; i++) if (r.nextInt(1440) == 0 && came[i] == 0) { came[i] = t; all.get(i).fresh = 1; }
      Plan.Place p = last > 0 && t < last + Plan.gap(all, t) ? null : Plan.pick(all, t);
      if (p == null) { t += 60000; continue; }
      int i = all.indexOf(p);
      if (p.last > 0 && t - p.last < H) throw new AssertionError("within an hour");
      p.posted(t);
      last = t;
      made[i]++;
      if (p.fresh > 0) { waits.add(t - came[i]); came[i] = 0; p.fresh = 0; }
      t += p.takes;
    }
    java.util.Arrays.sort(made);
    java.util.Collections.sort(waits);
    System.out.println("     a year: posts of a place " + made[0] + " to " + made[59] + ", a new video waited " + waits.get(waits.size() / 2) / 60000 + " min, 99 of 100 under " + waits.get(waits.size() * 99 / 100) / 60000);
    is("a year: every place has its 2 a day", made[0] >= 690 && made[59] <= 745, true);
  }
}
