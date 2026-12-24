package com.naimat.multiface.save;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Caption clean-up and the request to Groq; the same rules as MultiFace. */
public final class Captions {
  private static final Pattern SOURCE_WORDS =
      Pattern.compile(
          "(?i)link in (?:the |our |my )?bio|follow (?:us|me) on (?:instagram|tiktok)"
              + "|#(?:fyp|foryou|foryoupage|reels|reelsinstagram|instagram|tiktok|viralreels)(?![\\p{L}\\p{N}_])");

  private Captions() {}

  /** No @mentions, no "link in bio", no #fyp; lines stay lines. */
  public static String clean(String caption) {
    StringBuilder out = new StringBuilder();
    for (String line : (caption == null ? "" : caption).split("\\r?\\n")) {
      String s = line.replaceAll("(?<![\\p{L}\\p{N}_.])@[\\p{L}\\p{N}_.]+", " ");
      s = SOURCE_WORDS.matcher(s).replaceAll(" ");
      s = s.replaceAll("[ \\t\\u00a0]+", " ").trim();
      if (s.isEmpty() && (out.length() == 0 || out.toString().endsWith("\n\n"))) continue;
      out.append(s).append('\n');
    }
    return out.toString().trim();
  }

  public static List<String> hashtags(String caption) {
    List<String> out = new ArrayList<>();
    for (String w : clean(caption).split("\\s+")) if (w.startsWith("#")) out.add(w);
    return tags(out, 15);
  }

  /** Tidy #tags: letters and digits only, none twice. */
  public static List<String> tags(List<String> words, int max) {
    Set<String> seen = new HashSet<>();
    List<String> out = new ArrayList<>();
    for (String w : words) {
      String t = w.replaceAll("[^\\p{L}\\p{M}\\p{N}_]", "");
      if (!t.isEmpty() && out.size() < max && seen.add(t.toLowerCase(Locale.ROOT))) out.add("#" + t);
    }
    return out;
  }

  /** The caption without its hashtags. */
  public static String description(String caption) {
    String s = clean(caption).replaceAll("#[\\p{L}\\p{M}\\p{N}_]+", " ");
    return s.replaceAll("[ \\t]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{3,}", "\n\n").trim();
  }

  /** The first line, at most `max` letters, cut at a word. */
  public static String title(String caption, int max) {
    String t = description(caption).split("\\n")[0].trim();
    if (t.isEmpty()) t = clean(caption).replace("#", "").replaceAll("\\s+", " ").trim();
    if (t.codePointCount(0, t.length()) > max) {
      t = t.substring(0, t.offsetByCodePoints(0, max));
      int cut = t.lastIndexOf(' ');
      if (cut > max / 2) t = t.substring(0, cut);
    }
    return t.replaceAll("[,.:;\\- ]+$", "");
  }

  public static String prompt(String caption, String language, String style) {
    String lang = language == null || language.isBlank() ? "the same language as the caption" : language.trim();
    String about = style == null || style.isBlank() ? "general" : style.trim();
    return "You write titles and descriptions for re-posting a post from the channel owner's own"
        + " Instagram/TikTok to their YouTube and Facebook.\n"
        + "Channel style: " + about + ". Write in " + lang + ".\n"
        + "Rules: no Instagram/TikTok wording (no 'link in bio', no @mentions, no #fyp). Titles"
        + " under 90 characters, clear, searchable, no clickbait lies, at most 1 emoji. No hashtags"
        + " inside titles or descriptions; put 5 to 8 relevant, searchable ones in \"hashtags\"."
        + " Never invent facts, names, dates or links that are not in the caption.\n"
        + "Answer only JSON: {\"titles\":[3 different titles],\"description\":\"...\","
        + "\"hashtags\":[\"#...\"]}\n\nCaption:\n"
        + clean(caption);
  }
}
