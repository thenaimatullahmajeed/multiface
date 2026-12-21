//! Repost: picks the day's videos from the office's Instagram or TikTok
//! account for upload to YouTube and Facebook, names the files after their
//! caption, and decides whether a cleaned file is safe to upload.
//!
//! Network fetching and ffmpeg live in the app; everything here is pure and
//! tested.

use serde::{Deserialize, Serialize};
use std::collections::HashSet;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Source {
  #[default]
  Instagram,
  Tiktok,
}

impl Source {
  pub fn as_str(self) -> &'static str {
    match self {
      Source::Instagram => "instagram",
      Source::Tiktok => "tiktok",
    }
  }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Destination {
  Youtube,
  Facebook,
}

/// One post as fetched from the source account.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Item {
  pub id: String,
  /// Unix seconds.
  pub posted_at: u64,
  pub views: u64,
  pub likes: u64,
  pub comments: u64,
  #[serde(default)]
  pub shares: u64,
  pub duration_s: f64,
  pub caption: String,
}

impl Item {
  /// Likes, comments and shares per view; how much the people who saw it
  /// cared, independent of how many saw it.
  pub fn engagement(&self) -> f64 {
    let acts = (self.likes + self.comments * 3 + self.shares * 5) as f64;
    acts / (self.views.max(1) as f64)
  }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum Preset {
  /// Newest first. The recommended default.
  #[default]
  Recent,
  /// Most viewed of the last `hits_days` days.
  RecentHits,
  /// Most viewed ever.
  AllTime,
  /// Older posts that did well with the people who saw them.
  HiddenGems,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Rule {
  /// Videos per day (1–3 in the UI, any number works).
  pub per_day: u32,
  /// Tried in order; the next fills what the previous could not. A Mix such
  /// as "1 fresh + 1 hit + 1 all-time" is `slots`.
  pub chain: Vec<Preset>,
  /// When set, one video from each preset in turn instead of filling from
  /// the first preset.
  pub mix: bool,
  pub hits_days: u32,
  pub shorts_only: bool,
  pub min_views: u64,
  /// Captions containing any of these (case-insensitive) are skipped.
  pub skip_words: Vec<String>,
}

impl Default for Rule {
  fn default() -> Self {
    Rule {
      per_day: 3,
      chain: vec![Preset::Recent, Preset::RecentHits, Preset::AllTime],
      mix: false,
      hits_days: 30,
      shorts_only: false,
      min_views: 0,
      skip_words: Vec::new(),
    }
  }
}

/// YouTube makes anything up to three minutes a Short.
pub const SHORTS_MAX_S: f64 = 180.0;
const DAY: u64 = 86_400;
const GEM_MIN_AGE_DAYS: u64 = 60;

fn passes(rule: &Rule, it: &Item) -> bool {
  if rule.shorts_only && it.duration_s > SHORTS_MAX_S {
    return false;
  }
  if it.views < rule.min_views {
    return false;
  }
  let cap = it.caption.to_lowercase();
  !rule
    .skip_words
    .iter()
    .map(|w| w.trim().to_lowercase())
    .any(|w| !w.is_empty() && cap.contains(&w))
}

fn ranked<'a>(preset: Preset, rule: &Rule, items: &[&'a Item], now: u64) -> Vec<&'a Item> {
  let mut v: Vec<&Item> = items.to_vec();
  match preset {
    Preset::Recent => v.sort_by_key(|i| std::cmp::Reverse(i.posted_at)),
    Preset::RecentHits => {
      let from = now.saturating_sub(rule.hits_days.max(1) as u64 * DAY);
      v.retain(|i| i.posted_at >= from);
      v.sort_by_key(|i| std::cmp::Reverse(i.views));
    }
    Preset::AllTime => v.sort_by_key(|i| std::cmp::Reverse(i.views)),
    Preset::HiddenGems => {
      let before = now.saturating_sub(GEM_MIN_AGE_DAYS * DAY);
      v.retain(|i| i.posted_at <= before && i.views > 0);
      v.sort_by(|a, b| b.engagement().total_cmp(&a.engagement()));
    }
  }
  v
}

fn take_from<'a>(list: &[&'a Item], out: &mut Vec<String>, taken: &mut HashSet<&'a str>) -> bool {
  for it in list {
    if taken.insert(it.id.as_str()) {
      out.push(it.id.clone());
      return true;
    }
  }
  false
}

/// Today's picks: ids in the order they should appear. `done` holds ids that
/// went to every destination already; `pending` holds ids picked on an
/// earlier day but not uploaded yet (they stay, and don't use today's count).
pub fn pick(
  items: &[Item],
  rule: &Rule,
  done: &HashSet<String>,
  pending: &HashSet<String>,
  now: u64,
) -> Vec<String> {
  let pool: Vec<&Item> = items
    .iter()
    .filter(|i| !done.contains(&i.id) && !pending.contains(&i.id) && passes(rule, i))
    .collect();
  let chain = if rule.chain.is_empty() {
    Rule::default().chain
  } else {
    rule.chain.clone()
  };
  let want = rule.per_day as usize;
  let mut out: Vec<String> = Vec::new();
  let mut taken: HashSet<&str> = HashSet::new();
  let lists: Vec<Vec<&Item>> = chain.iter().map(|p| ranked(*p, rule, &pool, now)).collect();
  if rule.mix {
    // One from each preset in turn; a preset with nothing left is skipped.
    let mut progress = true;
    while out.len() < want && progress {
      progress = false;
      for list in &lists {
        if out.len() >= want {
          break;
        }
        if take_from(list, &mut out, &mut taken) {
          progress = true;
        }
      }
    }
  } else {
    for list in &lists {
      while out.len() < want && take_from(list, &mut out, &mut taken) {}
    }
  }
  out
}

/// Which destinations still need this video.
pub fn remaining(enabled: &[Destination], uploaded: &HashSet<Destination>) -> Vec<Destination> {
  enabled
    .iter()
    .copied()
    .filter(|d| !uploaded.contains(d))
    .collect()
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

/// `instagram_officebrand`: one folder per account, the source in front so
/// the same name on both platforms never mixes.
pub fn folder_name(source: Source, username: &str) -> String {
  let user: String = username
    .trim()
    .trim_start_matches('@')
    .chars()
    .filter(|c| c.is_alphanumeric() || *c == '_' || *c == '.')
    .collect();
  format!(
    "{}_{}",
    source.as_str(),
    if user.is_empty() { "account" } else { &user }
  )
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

  const NOW: u64 = 1_800_000_000;

  fn it(id: &str, days_ago: u64, views: u64, likes: u64, dur: f64) -> Item {
    Item {
      id: id.into(),
      posted_at: NOW - days_ago * DAY,
      views,
      likes,
      comments: 0,
      shares: 0,
      duration_s: dur,
      caption: format!("video {id}"),
    }
  }

  fn items() -> Vec<Item> {
    vec![
      it("new", 1, 100, 5, 30.0),
      it("hit", 10, 90_000, 900, 40.0),
      it("old_star", 400, 500_000, 2000, 50.0),
      it("gem", 200, 1_000, 400, 45.0),
      it("long", 3, 50, 1, 600.0),
    ]
  }

  fn none() -> HashSet<String> {
    HashSet::new()
  }

  #[test]
  fn default_rule_is_recent_first() {
    let r = Rule::default();
    assert_eq!(r.chain[0], Preset::Recent);
    assert_eq!(
      pick(&items(), &r, &none(), &none(), NOW),
      vec!["new", "long", "hit"]
    );
  }

  #[test]
  fn uploaded_and_pending_never_come_back() {
    let r = Rule {
      per_day: 2,
      ..Rule::default()
    };
    let done: HashSet<String> = ["new".to_string()].into();
    let pending: HashSet<String> = ["long".to_string()].into();
    assert_eq!(pick(&items(), &r, &done, &pending, NOW), vec!["hit", "gem"]);
  }

  #[test]
  fn fallback_fills_from_the_next_preset() {
    let r = Rule {
      per_day: 3,
      chain: vec![Preset::RecentHits, Preset::AllTime],
      hits_days: 30,
      ..Rule::default()
    };
    // Only three posts are in the last 30 days; all-time fills nothing more
    // because they come first.
    assert_eq!(
      pick(&items(), &r, &none(), &none(), NOW),
      vec!["hit", "new", "long"]
    );
  }

  #[test]
  fn mix_takes_one_from_each() {
    let r = Rule {
      per_day: 3,
      mix: true,
      chain: vec![Preset::Recent, Preset::RecentHits, Preset::AllTime],
      ..Rule::default()
    };
    assert_eq!(
      pick(&items(), &r, &none(), &none(), NOW),
      vec!["new", "hit", "old_star"]
    );
  }

  #[test]
  fn hidden_gems_are_old_and_loved() {
    let r = Rule {
      per_day: 1,
      chain: vec![Preset::HiddenGems],
      ..Rule::default()
    };
    assert_eq!(pick(&items(), &r, &none(), &none(), NOW), vec!["gem"]);
  }

  #[test]
  fn filters_apply() {
    let r = Rule {
      per_day: 5,
      shorts_only: true,
      min_views: 60,
      skip_words: vec!["HIT".into()],
      ..Rule::default()
    };
    assert_eq!(
      pick(&items(), &r, &none(), &none(), NOW),
      vec!["new", "gem", "old_star"]
    );
  }

  #[test]
  fn remaining_destinations() {
    let up: HashSet<Destination> = [Destination::Youtube].into();
    assert_eq!(
      remaining(&[Destination::Youtube, Destination::Facebook], &up),
      vec![Destination::Facebook]
    );
    assert!(remaining(&[Destination::Youtube], &up).is_empty());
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
      "tiktok_Office.Fun"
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
