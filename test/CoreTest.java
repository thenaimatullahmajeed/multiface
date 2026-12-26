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
    java.util.List<Plan.Place> all = new java.util.ArrayList<>();
    for (int i = 0; i < 60; i++) all.add(new Plan.Place("p" + i, java.util.Collections.nCopies(14, "v"), 2, 0, 0, 0, false, i % 2 == 0 ? 240000 : 660000));
    long end = 0;
    int first = 0;
    java.util.Map<String, Long> last = new java.util.HashMap<>();
    for (Plan.Slot s : Plan.forecast(all, now, 900)) {
      if (s.at() < end || last.containsKey(s.key()) && s.at() - last.get(s.key()) < Plan.REST) throw new AssertionError("posts too close");
      end = s.at() + 240000;
      last.put(s.key(), s.at());
      if (s.at() < Plan.tomorrow(now)) first++;
    }
    is("60 places, 14 videos each: all find a time", last.size(), 60);
    is("missed: at most one more day", Plan.owed(2, 0, 0, 5, false) + Plan.owed(2, 0, 1, 1, false) * 10 + Plan.owed(2, 2, 2, 1, true) * 100, 12);
    is("urdu tag", Captions.tags(List.of("#اسکالرشپ", "a b!"), 5), List.of("#اسکالرشپ", "#ab"));
    is("cut at a word", Captions.title("one two three four five", 12), "one two");
    is("no caption, or only pictures or a shop's words", Captions.wordless("") && Captions.wordless("\uD83D\uDD25\u2764\uFE0F") && Captions.wordless("DM for price @shop.pk") && !Captions.wordless("Lamp"), true);
    is("only the emojis", Captions.emojis("Sure: \uD83D\uDC20, 2 \uD83C\uDF0A!\uD83D\uDD25\uD83D\uDD25", 3), "\uD83D\uDC20\uD83C\uDF0A\uD83D\uDD25");
    is("empty", Captions.title("", 90), "");
    is("not an mp4", Links.find(null).size(), 0);
  }
}
