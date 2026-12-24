import com.naimat.multiface.save.Captions;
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
    is("description", Captions.description(c), "Fully funded scholarship in Turkey 2027!\n\nApply now,");
    is("urdu tag", Captions.tags(List.of("#اسکالرشپ", "a b!"), 5), List.of("#اسکالرشپ", "#ab"));
    is("cut at a word", Captions.title("one two three four five", 12), "one two");
    is("empty", Captions.title("", 90), "");
    is("not an mp4", Links.find(null).size(), 0);
  }
}
