//! Repost: one video at a time, the one the person clicked on the office's
//! own Instagram or TikTok page, made ready for YouTube or Facebook. This part names
//! the file after its caption, prepares the text, and decides whether a
//! cleaned file is safe to upload.
//!
//! The browser hands the video over and ffmpeg runs in the app; everything
//! here is pure and tested.

use serde::{Deserialize, Serialize};
use std::collections::HashSet;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Destination {
  Youtube,
  Facebook,
}

// ---------------------------------------------------------------- captions

const SOURCE_PHRASES: &[&str] = &[
  "link in bio",
  "link in my bio",
  "link in the bio",
  "check bio",
  "tap the link",
  "follow for more",
  "#fyp",
  "#foryou",
  "#foryoupage",
  "#reels",
  "#reelsinstagram",
  "#instagram",
  "#tiktok",
];

/// The caption without @mentions and platform-only phrases, whitespace tidied.
pub fn clean_caption(caption: &str) -> String {
  let mut words: Vec<String> = Vec::new();
  for w in caption.split_whitespace() {
    if w.starts_with('@') && w.len() > 1 {
      continue;
    }
    words.push(w.to_string());
  }
  let mut s = words.join(" ");
  for p in SOURCE_PHRASES {
    loop {
      let lower = s.to_lowercase();
      let Some(at) = lower.find(p) else { break };
      // Only remove whole tags/phrases, not a prefix of a longer hashtag.
      let end = at + p.len();
      let next = s[end..].chars().next();
      if p.starts_with('#') && next.is_some_and(|c| c.is_alphanumeric() || c == '_') {
        break;
      }
      s.replace_range(at..end, "");
    }
  }
  s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Hashtags in the caption, in order, without duplicates.
pub fn hashtags(caption: &str) -> Vec<String> {
  let mut seen = HashSet::new();
  clean_caption(caption)
    .split_whitespace()
    .filter(|w| w.starts_with('#') && w.len() > 1)
    .map(|w| {
      w.trim_end_matches(|c: char| !c.is_alphanumeric() && c != '_')
        .to_string()
    })
    .filter(|w| w.len() > 1 && seen.insert(w.to_lowercase()))
    .collect()
}

/// A title from the caption: the text before the hashtags, first line,
/// at most `max` characters, cut at a word.
pub fn title_from_caption(caption: &str, max: usize) -> String {
  let clean = clean_caption(caption);
  let first: Vec<&str> = clean
    .split_whitespace()
    .take_while(|w| !w.starts_with('#'))
    .collect();
  let mut text = first.join(" ");
  if text.is_empty() {
    text = clean.replace('#', "");
  }
  let text = text.trim().to_string();
  if text.chars().count() <= max {
    return text;
  }
  let mut out = String::new();
  for w in text.split_whitespace() {
    let next = if out.is_empty() {
      w.to_string()
    } else {
      format!("{out} {w}")
    };
    if next.chars().count() > max {
      break;
    }
    out = next;
  }
  if out.is_empty() {
    out = text.chars().take(max).collect();
  }
  out
    .trim_end_matches([',', '.', '-', ':', ';', ' '])
    .to_string()
}

const RESERVED: &[&str] = &[
  "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8",
  "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
];

/// A Windows-safe file name (no extension) that YouTube will use as the
/// title. Falls back to `fallback` when nothing usable is left.
pub fn file_stem(title: &str, fallback: &str) -> String {
  let mut s: String = title
    .chars()
    .map(|c| match c {
      '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => ' ',
      c if c.is_control() => ' ',
      c => c,
    })
    .collect();
  s = s.split_whitespace().collect::<Vec<_>>().join(" ");
  s = s.trim_end_matches(['.', ' ']).to_string();
  if s.chars().count() > 100 {
    s = s
      .chars()
      .take(100)
      .collect::<String>()
      .trim_end_matches(['.', ' '])
      .to_string();
  }
  if s.is_empty() || RESERVED.contains(&s.to_uppercase().as_str()) {
    return fallback.to_string();
  }
  s
}

/// The bare username from whatever was pasted: `@name`, `name`, or a profile
/// link such as `https://www.instagram.com/name/?hl=en` or
/// `https://www.tiktok.com/@name`.
pub fn normalize_username(input: &str) -> String {
  let mut s = input.trim();
  if let Some(i) = s.find("://") {
    s = &s[i + 3..];
  }
  // Drop the host when there is one.
  if s.contains('/') {
    let mut parts = s.splitn(2, '/');
    let host = parts.next().unwrap_or("");
    if host.contains('.') {
      s = parts.next().unwrap_or("");
    }
  }
  let s = s.split(['?', '#']).next().unwrap_or("");
  let first = s.split('/').find(|p| !p.is_empty()).unwrap_or("");
  // Instagram and TikTok usernames are lower case; "Naimat_Majeed" is
  // the account "naimat_majeed".
  first
    .trim_start_matches('@')
    .chars()
    .filter(|c| c.is_alphanumeric() || *c == '_' || *c == '.')
    .flat_map(char::to_lowercase)
    .collect()
}

/// Where a video was clicked.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Source {
  #[default]
  Instagram,
  Tiktok,
}

/// How an office account is written in the list: `name` on Instagram,
/// `tiktok:name` on TikTok. The same name on the two sites can belong to two
/// people, so each is confirmed on its own.
pub fn account_key(source: Source, username: &str) -> String {
  let user = normalize_username(username);
  match source {
    _ if user.is_empty() => user,
    Source::Instagram => user,
    Source::Tiktok => format!("tiktok:{user}"),
  }
}

/// The account key from what a person typed or pasted: a TikTok link or
/// `tiktok:name` is TikTok, anything else Instagram.
pub fn account_from_text(text: &str) -> String {
  let t = text.trim();
  let lower = t.to_lowercase();
  if let Some(name) = lower.strip_prefix("tiktok:") {
    return account_key(Source::Tiktok, name);
  }
  if lower.contains("tiktok.com") {
    return account_key(Source::Tiktok, t);
  }
  account_key(Source::Instagram, t)
}

/// `instagram_officebrand`: one folder per account, the site in front so the
/// same name on both never mixes.
pub fn folder_name(source: Source, username: &str) -> String {
  let user = normalize_username(username);
  format!(
    "{}_{}",
    match source {
      Source::Instagram => "instagram",
      Source::Tiktok => "tiktok",
    },
    if user.is_empty() { "account" } else { &user }
  )
}

/// Whether the browser may fetch this address as a video: only the file
/// servers of the site it was clicked on.
pub fn is_source_file(source: Source, host: &str) -> bool {
  let ends = |list: &[&str]| list.iter().any(|d| host.ends_with(d));
  match source {
    Source::Instagram => ends(&[".cdninstagram.com", ".fbcdn.net"]),
    Source::Tiktok => ends(&[
      ".tiktok.com",
      ".tiktokcdn.com",
      ".tiktokcdn-us.com",
      ".tiktokcdn-eu.com",
      ".tiktokv.com",
      ".tiktokv.us",
      ".tiktokv.eu",
    ]),
  }
}

/// A description that ends with its hashtags: the ones already in the text
/// stay where they are, missing ones go on a last line. At most `max` tags
/// are added.
pub fn with_hashtags(description: &str, tags: &[String], max: usize) -> String {
  let lower = description.to_lowercase();
  let mut seen = HashSet::new();
  let add: Vec<String> = tags
    .iter()
    .filter_map(|t| {
      let t: String = t
        .trim()
        .trim_start_matches('#')
        .chars()
        .filter(|c| c.is_alphanumeric() || *c == '_')
        .collect();
      if t.is_empty() {
        return None;
      }
      let tag = format!("#{t}");
      let l = tag.to_lowercase();
      let present = lower
        .split_whitespace()
        .any(|w| w.trim_end_matches(|c: char| !c.is_alphanumeric() && c != '_') == l);
      (!present && seen.insert(l)).then_some(tag)
    })
    .take(max)
    .collect();
  let d = description.trim();
  match (d.is_empty(), add.is_empty()) {
    (_, true) => d.to_string(),
    (true, false) => add.join(" "),
    (false, false) => format!("{d}\n\n{}", add.join(" ")),
  }
}

// ------------------------------------------------------- metadata checker

/// What the checker found in a file (from `ffprobe -show_format
/// -show_streams -of json`).
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Leak {
  pub key: String,
  pub value: String,
}

/// Tags any encoded video carries and that say nothing about where it came
/// from. Everything else is a leak.
fn allowed_tag(key: &str, value: &str, expected_title: &str) -> bool {
  let k = key.to_ascii_lowercase();
  match k.as_str() {
    "major_brand" | "minor_version" | "compatible_brands" | "language" | "vendor_id" => {
      // Apple's "qt  " brand marks an iPhone/QuickTime original.
      !(k == "major_brand" && value.trim() == "qt")
    }
    "handler_name" => matches!(value.trim(), "VideoHandler" | "SoundHandler" | ""),
    "encoder" => value.trim().starts_with("Lavf") || value.trim().starts_with("Lavc"),
    "title" => value.trim() == expected_title.trim(),
    "creation_time" => true, // checked separately against the expected time
    _ => false,
  }
}

fn scan_tags(
  tags: Option<&serde_json::Value>,
  place: &str,
  title: &str,
  creation: &str,
  leaks: &mut Vec<Leak>,
) {
  let Some(obj) = tags.and_then(|t| t.as_object()) else {
    return;
  };
  for (k, val) in obj {
    let s = val
      .as_str()
      .map(str::to_string)
      .unwrap_or_else(|| val.to_string());
    let bad = if k.eq_ignore_ascii_case("creation_time") {
      !creation.is_empty() && s.trim() != creation
    } else {
      !allowed_tag(k, &s, title)
    };
    if bad {
      leaks.push(Leak {
        key: format!("{place}:{k}"),
        value: s,
      });
    }
  }
}

/// Every tag in the probe output that could tell where the video came from.
/// An empty list means the file may be uploaded.
pub fn check_probe(
  probe_json: &str,
  expected_title: &str,
  expected_creation: &str,
) -> Result<Vec<Leak>, String> {
  let v: serde_json::Value = serde_json::from_str(probe_json).map_err(|e| e.to_string())?;
  let mut leaks = Vec::new();
  scan_tags(
    v.pointer("/format/tags"),
    "format",
    expected_title,
    expected_creation,
    &mut leaks,
  );
  if let Some(streams) = v.get("streams").and_then(|s| s.as_array()) {
    for (i, st) in streams.iter().enumerate() {
      scan_tags(
        st.get("tags"),
        &format!("stream{i}"),
        expected_title,
        expected_creation,
        &mut leaks,
      );
      if let Some(side) = st.get("side_data_list").and_then(|s| s.as_array()) {
        for sd in side {
          let t = sd
            .get("side_data_type")
            .and_then(|t| t.as_str())
            .unwrap_or("");
          // Rotation (display matrix) is how the video should be shown, not
          // where it came from; anything else is reported.
          if !t.is_empty() && t != "Display Matrix" {
            leaks.push(Leak {
              key: format!("stream{i}:side_data"),
              value: t.to_string(),
            });
          }
        }
      }
    }
  }
  if let Some(ch) = v.get("chapters").and_then(|c| c.as_array()) {
    if !ch.is_empty() {
      leaks.push(Leak {
        key: "chapters".into(),
        value: ch.len().to_string(),
      });
    }
  }
  Ok(leaks)
}

/// ffmpeg arguments that copy the streams untouched and drop every tag,
/// chapter and data track, then write only the title and creation time.
pub fn clean_args(input: &str, output: &str, title: &str, creation_time: &str) -> Vec<String> {
  let mut a: Vec<String> = [
    "-hide_banner",
    "-loglevel",
    "error",
    "-y",
    "-i",
    input,
    "-map",
    "0:v:0",
    "-map",
    "0:a?",
    "-c",
    "copy",
    "-map_metadata",
    "-1",
    "-map_metadata:s",
    "-1",
    "-map_chapters",
    "-1",
    "-dn",
    "-sn",
    "-fflags",
    "+bitexact",
    "-flags:v",
    "+bitexact",
    "-flags:a",
    "+bitexact",
    "-metadata:s:v:0",
    "handler_name=VideoHandler",
    "-metadata:s:a:0",
    "handler_name=SoundHandler",
    "-movflags",
    "+faststart",
  ]
  .iter()
  .map(|s| s.to_string())
  .collect();
  a.push("-metadata".into());
  a.push(format!("title={title}"));
  if !creation_time.is_empty() {
    a.push("-metadata".into());
    a.push(format!("creation_time={creation_time}"));
  }
  a.push(output.into());
  a
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn accounts_are_kept_per_site() {
    assert_eq!(account_from_text("@ScholarshipPost"), "scholarshippost");
    assert_eq!(
      account_from_text("https://www.instagram.com/scholarshippost/"),
      "scholarshippost"
    );
    assert_eq!(
      account_from_text("https://www.tiktok.com/@Office_Fun?lang=en"),
      "tiktok:office_fun"
    );
    assert_eq!(account_from_text("tiktok:office_fun"), "tiktok:office_fun");
    assert_eq!(account_key(Source::Tiktok, "@"), "");
    assert!(is_source_file(
      Source::Tiktok,
      "v16-webapp-prime.tiktok.com"
    ));
    assert!(is_source_file(
      Source::Instagram,
      "scontent.cdninstagram.com"
    ));
    assert!(!is_source_file(
      Source::Instagram,
      "v16-webapp-prime.tiktok.com"
    ));
    assert!(!is_source_file(Source::Tiktok, "eviltiktok.com"));
  }

  #[test]
  fn hashtags_go_last_once() {
    let tags: Vec<String> = ["#AI", "ai", "study tips", "#Scholarship", ""]
      .iter()
      .map(|s| s.to_string())
      .collect();
    assert_eq!(
      with_hashtags("Apply now. #ai", &tags, 8),
      "Apply now. #ai\n\n#studytips #Scholarship"
    );
    assert_eq!(with_hashtags("", &tags, 1), "#AI");
    assert_eq!(with_hashtags(" text ", &[], 8), "text");
  }

  #[test]
  fn caption_cleanup() {
    let c = "New AI tool for editors 🔥 @office_brand link in bio #ai #fyp #fypage #reels";
    assert_eq!(clean_caption(c), "New AI tool for editors 🔥 #ai #fypage");
    assert_eq!(hashtags(c), vec!["#ai", "#fypage"]);
    assert_eq!(title_from_caption(c, 100), "New AI tool for editors 🔥");
  }

  #[test]
  fn title_cut_at_a_word() {
    let t = title_from_caption("one two three four five", 12);
    assert_eq!(t, "one two");
    assert_eq!(title_from_caption("#only #tags", 50), "only tags");
  }

  #[test]
  fn usernames_from_links() {
    assert_eq!(
      normalize_username("https://www.instagram.com/jesskbacon?hvrq=MW4ydWE0MWFoajB3YQ=="),
      "jesskbacon"
    );
    assert_eq!(
      normalize_username("instagram.com/office.brand/"),
      "office.brand"
    );
    assert_eq!(
      normalize_username("https://www.tiktok.com/@office_fun?lang=en"),
      "office_fun"
    );
    assert_eq!(normalize_username("@office_fun"), "office_fun");
    assert_eq!(normalize_username(" officebrand "), "officebrand");
    assert_eq!(normalize_username("Naimat_Majeed"), "naimat_majeed");
  }

  #[test]
  fn safe_file_names() {
    assert_eq!(
      file_stem("How to: fix *this*? / now.", "x"),
      "How to fix this now"
    );
    assert_eq!(file_stem("con", "video_1"), "video_1");
    assert_eq!(file_stem("   ", "video_1"), "video_1");
    assert_eq!(file_stem(&"a".repeat(150), "x").len(), 100);
    assert_eq!(
      folder_name(Source::Tiktok, "@Office.Fun "),
      "tiktok_office.fun"
    );
    assert_eq!(folder_name(Source::Instagram, "@@"), "instagram_account");
  }

  #[test]
  fn checker_flags_iphone_and_source_tags() {
    let probe = r#"{"format":{"tags":{"major_brand":"qt  ","com.apple.quicktime.location.ISO6709":"+30.70+070.65/","com.apple.quicktime.model":"iPhone 15","creation_time":"2025-01-01T10:00:00.000000Z","encoder":"Lavf61.7.100"}},
      "streams":[{"tags":{"handler_name":"Core Media Video","creation_time":"2025-01-01T10:00:00.000000Z"}}]}"#;
    let leaks = check_probe(probe, "Title", "2026-12-15T12:00:00.000000Z").unwrap();
    let keys: Vec<&str> = leaks.iter().map(|l| l.key.as_str()).collect();
    assert!(keys.contains(&"format:major_brand"));
    assert!(keys.contains(&"format:com.apple.quicktime.location.ISO6709"));
    assert!(keys.contains(&"format:com.apple.quicktime.model"));
    assert!(keys.contains(&"format:creation_time"));
    assert!(keys.contains(&"stream0:handler_name"));
    assert!(!keys.contains(&"format:encoder"));
  }

  #[test]
  fn checker_passes_a_clean_file() {
    let probe = r#"{"format":{"tags":{"major_brand":"isom","minor_version":"512","compatible_brands":"isomiso2avc1mp41","title":"My video","creation_time":"2026-12-15T12:00:00.000000Z","encoder":"Lavf61.7.100"}},
      "streams":[{"tags":{"language":"und","handler_name":"VideoHandler","vendor_id":"[0][0][0][0]"},"side_data_list":[{"side_data_type":"Display Matrix"}]},{"tags":{"handler_name":"SoundHandler"}}]}"#;
    assert!(
      check_probe(probe, "My video", "2026-12-15T12:00:00.000000Z")
        .unwrap()
        .is_empty()
    );
  }

  #[test]
  fn clean_args_drop_everything_then_set_two_tags() {
    let a = clean_args("in.mov", "out.mp4", "T", "2026-12-15T12:00:00Z");
    let s = a.join(" ");
    assert!(s.contains("-map_metadata -1"));
    assert!(s.contains("-c copy"));
    assert!(s.contains("title=T"));
    assert!(s.ends_with("out.mp4"));
  }
}
