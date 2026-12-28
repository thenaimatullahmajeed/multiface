package com.naimat.multiface.save;

import java.util.List;
import java.util.Map;

/** The pages of the three sites that an office is used with. */
final class Sites {
  static final List<String> ALL = List.of("fb", "yt", "tt");
  static final Map<String, String> NAME = Map.of("fb", "Facebook", "yt", "YouTube", "tt", "TikTok");
  /** The buttons below each site: words and page, side by side. */
  static final Map<String, String[]> BAR =
      Map.of(
          "yt", new String[] {"Stats", "/analytics/tab-overview/period-default", "Shorts", "/videos/short", "Videos", "/videos/upload", "Upload", "/videos/upload?d=ud", "Earnings", "/monetization"},
          "fb", new String[] {"Stats", "/professional_dashboard/insights/", "Posts", "/me/", "Comments", "/professional_dashboard/comments_manager/", "Upload", "/reels/create/"},
          "tt", new String[] {"Stats", "/tiktokstudio/analytics", "Posts", "/tiktokstudio/content", "Comments", "/tiktokstudio/comment", "Upload", "/tiktokstudio/upload"});

  private Sites() {}

  static String base(String to) {
    return to.equals("yt") ? "https://studio.youtube.com" : to.equals("fb") ? "https://www.facebook.com" : "https://www.tiktok.com";
  }

  /** Where a person signs in; the sites send on from there what they want to. */
  static String door(String to) {
    return to.equals("yt") ? base(to) + "/" : to.equals("fb") ? base(to) + "/" : base(to) + "/login?redirect_url=https%3A%2F%2Fwww.tiktok.com%2Ftiktokstudio%2Fupload";
  }

  static String upload(String to) {
    return to.equals("fb") ? "/reels/create/" : to.equals("tt") ? "/tiktokstudio/upload" : "/videos/upload?d=ud";
  }

  /** The site that this page belongs to, "" when it is another one's. */
  static String of(String url) {
    return url.matches("https://(\\w+\\.)*(youtube|google)\\.com/.*") ? "yt" : url.matches("https://(\\w+\\.)*facebook\\.com/.*") ? "fb" : url.matches("https://(\\w+\\.)*tiktok\\.com/.*") ? "tt" : "";
  }

  /** A sign-in or a check of the site: read best at the width of a phone. */
  static boolean narrow(String url) {
    return url.startsWith("https://accounts.google.com/") || url.matches("https://\\w+\\.(facebook|tiktok)\\.com/(login|checkpoint|two_step_verification|recover).*");
  }
}
