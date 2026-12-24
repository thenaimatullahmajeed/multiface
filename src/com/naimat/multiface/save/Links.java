package com.naimat.multiface.save;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Post links as people copy them: long, short, or inside a message. */
public final class Links {
  public static final String IG = "instagram";
  public static final String TT = "tiktok";

  private static final Pattern URL =
      Pattern.compile("(?<![\\w.-])(?:https?://)?(?:[\\w-]+\\.)*(?:instagram|tiktok)\\.com/[^\\s\"'<>]+");
  private static final Pattern IG_CODE =
      Pattern.compile("/(?:reel|reels|p|tv)/([\\w-]{5,})", Pattern.CASE_INSENSITIVE);
  private static final Pattern TT_CODE = Pattern.compile("/(?:video|photo)/(\\d{8,})");
  private static final List<String> IG_FILES = List.of(".cdninstagram.com", ".fbcdn.net");
  private static final List<String> TT_FILES =
      List.of(
          ".tiktok.com",
          ".tiktokcdn.com",
          ".tiktokcdn-us.com",
          ".tiktokcdn-eu.com",
          ".tiktokv.com",
          ".tiktokv.us",
          ".tiktokv.eu");

  private Links() {}

  /** One post: `code` is empty for a short link, known once the page opens. */
  public record Post(String site, String code, String url) {
    public String id() {
      return code.isEmpty() ? "" : site + ":" + code;
    }
  }

  public static List<Post> find(String text) {
    LinkedHashSet<Post> out = new LinkedHashSet<>();
    Matcher m = URL.matcher(text == null ? "" : text);
    while (m.find()) {
      String url = m.group().replaceFirst("^(?!https?://)", "https://");
      url = url.replaceFirst("^http://", "https://").replaceFirst("[).,;!]+$", "");
      Post p = post(url);
      if (p != null) out.add(p);
    }
    return new ArrayList<>(out);
  }

  private static Post post(String url) {
    String host;
    try {
      host = URI.create(url.replaceFirst("[?#].*$", "")).getHost();
    } catch (IllegalArgumentException e) {
      return null;
    }
    if (host == null) return null;
    host = host.toLowerCase(Locale.ROOT);
    if (host.equals("instagram.com") || host.endsWith(".instagram.com")) {
      Matcher c = IG_CODE.matcher(url);
      // instagram.com/share/... only says which post after it is opened.
      if (url.contains("/share/")) return new Post(IG, "", url);
      return c.find()
          ? new Post(IG, c.group(1), "https://www.instagram.com/p/" + c.group(1) + "/")
          : null;
    }
    if (host.equals("tiktok.com") || host.endsWith(".tiktok.com")) {
      Matcher c = TT_CODE.matcher(url);
      if (c.find()) return new Post(TT, c.group(1), url.replaceFirst("[?#].*$", ""));
      boolean shortened = host.startsWith("vm.") || host.startsWith("vt.") || url.contains("/t/");
      return shortened ? new Post(TT, "", url) : null;
    }
    return null;
  }

  /** Whether a file may be fetched from this server for a post of this site. */
  public static boolean isFileServer(String site, String host) {
    if (host == null) return false;
    String h = host.toLowerCase(Locale.ROOT);
    for (String end : site.equals(TT) ? TT_FILES : IG_FILES) if (h.endsWith(end)) return true;
    return false;
  }

  /** `instagram:name`, from a name, an @name or a profile link; "" if none. */
  public static String account(String text, String defaultSite) {
    String t = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
    String site = t.contains("tiktok.com") ? TT : t.contains("instagram.com") ? IG : defaultSite;
    t = t.replaceFirst("[?#].*$", "").replaceFirst("^(?:https?://)?[\\w.]*(?:instagram|tiktok)\\.com/", "");
    t = t.replaceFirst("^@+", "").replaceFirst("/.*$", "");
    return t.matches("[\\w.]{1,40}") ? site + ":" + t : "";
  }
}
