//! MultiFace Repost: the day's videos from the office's Instagram or TikTok
//! account, cleaned of every trace of where they came from, ready to drag
//! into YouTube Studio or Facebook's reel composer.
//!
//! Fetching uses the profile's own signed-in session (its cookies, through
//! its proxy), reading only the public posts of the account named in the
//! profile's settings. Uploading stays manual: this module only prepares
//! files and remembers what went where.

use crate::profile::{BrowserProfile, ProfileManager};
use crate::proxy_manager::{ProxyManager, PROXY_MANAGER};
use multiface_core::repost::{self, Destination, Item, Rule, Source};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Duration;

const MAGIC: &[u8; 6] = b"MFGRQ1";
const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36";
/// Pages read on the first full crawl of an account, and on a daily refresh.
const FULL_PAGES: usize = 12;
const DAILY_PAGES: usize = 2;

fn err(code: &str) -> String {
  serde_json::json!({ "code": code }).to_string()
}

fn now() -> u64 {
  std::time::SystemTime::now()
    .duration_since(std::time::UNIX_EPOCH)
    .map(|d| d.as_secs())
    .unwrap_or(0)
}

fn today() -> String {
  chrono::Local::now().format("%Y-%m-%d").to_string()
}

// ------------------------------------------------------------------ store

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct RepostSettings {
  pub enabled: bool,
  pub source: Source,
  pub username: String,
  pub youtube: bool,
  pub facebook: bool,
  pub rule: Rule,
  /// One line about the channel, for Groq ("Tech tutorials, friendly").
  pub style: String,
  /// Empty = the caption's own language.
  pub language: String,
}

impl Default for RepostSettings {
  fn default() -> Self {
    RepostSettings {
      enabled: false,
      source: Source::Instagram,
      username: String::new(),
      youtube: true,
      facebook: false,
      rule: Rule::default(),
      style: String::new(),
      language: String::new(),
    }
  }
}

impl RepostSettings {
  fn destinations(&self) -> Vec<Destination> {
    let mut d = Vec::new();
    if self.youtube {
      d.push(Destination::Youtube);
    }
    if self.facebook {
      d.push(Destination::Facebook);
    }
    d
  }
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct GroqKey {
  pub label: String,
  /// Unix seconds until which this key is resting after a rate limit.
  pub resting_until: u64,
  pub last_error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct Global {
  /// Root folder for videos; `<root>\MultiFace Videos\<source>_<user>`.
  pub root: String,
  pub groq_keys: Vec<GroqKey>,
  pub groq_model: String,
  pub shortcut: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
#[serde(rename_all = "snake_case")]
pub enum Stage {
  #[default]
  Waiting,
  Downloading,
  Cleaning,
  Ready,
  Failed,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct QueueItem {
  pub id: String,
  pub caption: String,
  pub thumb: String,
  pub video_url: String,
  pub views: u64,
  pub likes: u64,
  pub posted_at: u64,
  pub duration_s: f64,
  pub picked_day: String,
  pub stage: Stage,
  pub progress: f32,
  pub error: Option<String>,
  pub file: Option<String>,
  pub titles: Vec<String>,
  pub title: String,
  pub youtube_description: String,
  pub facebook_title: String,
  pub facebook_description: String,
  pub hashtags: Vec<String>,
  pub uploaded: Vec<Destination>,
  pub checker_ok: bool,
  /// The app could not download it: the profile's browser does.
  #[serde(default)]
  pub browser_download: bool,
  /// Local copy of the preview picture, used as the drag image.
  #[serde(default)]
  pub thumb_file: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct ProfileState {
  /// The account the browser should look up for the "Found" line.
  pub check_user: String,
  /// What the browser found for it.
  pub account: Option<AccountCheck>,
  /// Everything seen on the account, by id.
  pub items: BTreeMap<String, Item>,
  pub video_urls: HashMap<String, String>,
  pub thumbs: HashMap<String, String>,
  pub crawled_full: bool,
  pub last_fetch: u64,
  pub last_pick_day: String,
  pub queue: Vec<QueueItem>,
  /// Ids that went to every destination; never picked again.
  pub done: HashSet<String>,
  /// The app could not read the account itself: the profile's MultiFace
  /// extension does it from the open browser (same sign-in, same address).
  #[serde(default)]
  pub want_browser_fetch: bool,
  /// When the browser last started reading the account.
  #[serde(default)]
  pub last_browser_try: u64,
  /// When the browser last took the account check.
  #[serde(default)]
  pub last_check_try: u64,
  /// Why the last fetch or preparation failed, shown to the person.
  #[serde(default)]
  pub last_error: Option<String>,
  /// Shared with this profile's MultiFace extension, so it reaches only its
  /// own videos on the local server.
  pub token: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
struct Db {
  global: Global,
  profiles: HashMap<String, RepostSettings>,
  state: HashMap<String, ProfileState>,
}

static DB: Mutex<Option<Db>> = Mutex::new(None);

/// This profile's extension token (made on first use).
pub fn token_for(profile_id: &str) -> String {
  with_db(|db| {
    let st = db.state.entry(profile_id.to_string()).or_default();
    if st.token.len() < 32 {
      use rand::RngExt as _;
      st.token = (0..20)
        .map(|_| format!("{:02x}", rand::rng().random::<u8>()))
        .collect();
    }
    st.token.clone()
  })
}

/// The profile a token belongs to.
pub fn profile_for_token(token: &str) -> Option<String> {
  if token.len() < 32 {
    return None;
  }
  read_db(|db| {
    db.state
      .iter()
      .find(|(_, s)| s.token == token)
      .map(|(id, _)| id.clone())
  })
}

static BUSY: Mutex<Option<HashSet<String>>> = Mutex::new(None);

/// What the profile's browser is doing now, as it reports it (not saved).
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct BrowserProgress {
  /// "checking", "reading" or "downloading".
  stage: String,
  done: u64,
  total: u64,
  /// Posts found so far while reading.
  posts: u64,
  /// The video being downloaded.
  item: String,
  #[serde(skip)]
  at: u64,
}

struct Live {
  progress: HashMap<String, BrowserProgress>,
  /// When each profile's browser last asked for work.
  seen: HashMap<String, u64>,
}

static LIVE: Mutex<Option<Live>> = Mutex::new(None);

fn live<T>(f: impl FnOnce(&mut Live) -> T) -> T {
  let mut g = LIVE.lock().unwrap_or_else(|p| p.into_inner());
  f(g.get_or_insert_with(|| Live {
    progress: HashMap::new(),
    seen: HashMap::new(),
  }))
}

/// The browser asked for work: it is open.
pub fn browser_seen(profile_id: &str) {
  live(|l| l.seen.insert(profile_id.to_string(), now()));
}

/// A step the browser reports. A download's bytes move its queue item.
pub fn browser_progress(profile_id: &str, mut p: BrowserProgress) {
  p.at = now();
  if p.stage == "downloading" && !p.item.is_empty() && p.total > 0 {
    let frac = (p.done as f64 / p.total as f64).clamp(0.0, 1.0) as f32;
    update_item(profile_id, &p.item, |x| {
      x.stage = Stage::Downloading;
      x.progress = frac;
    });
  }
  live(|l| l.progress.insert(profile_id.to_string(), p));
}

fn clear_browser_progress(profile_id: &str) {
  live(|l| l.progress.remove(profile_id));
}

/// One line and one bar for the screens: what is happening and how far.
#[derive(Debug, Clone, Serialize, Default)]
pub struct ProgressView {
  /// idle, open_profile, checking, reading, preparing, ready, error
  stage: String,
  done: u64,
  total: u64,
  posts: u64,
  percent: u8,
  browser_open: bool,
}

fn progress_view(profile_id: &str, st: &ProfileState, enabled: bool) -> ProgressView {
  let (bp, seen) = live(|l| {
    (
      l.progress.get(profile_id).cloned(),
      l.seen.get(profile_id).copied().unwrap_or(0),
    )
  });
  let browser_open = now().saturating_sub(seen) < 45;
  let mut v = ProgressView {
    browser_open,
    ..Default::default()
  };
  let fresh = bp
    .as_ref()
    .filter(|p| now().saturating_sub(p.at) < 90 && p.stage != "downloading");
  if let Some(p) = fresh {
    v.stage = p.stage.clone();
    v.done = p.done;
    v.total = p.total;
    v.posts = p.posts;
    v.percent = match p.stage.as_str() {
      "checking" => 5,
      _ => (10 + 30 * p.done.min(p.total) / p.total.max(1)) as u8,
    };
    return v;
  }
  let active: Vec<&QueueItem> = st
    .queue
    .iter()
    .filter(|q| q.stage != Stage::Failed)
    .collect();
  let ready = active.iter().filter(|q| q.stage == Stage::Ready).count() as u64;
  let total = active.len() as u64;
  if total > 0 && ready < total {
    let partial: f32 = active
      .iter()
      .filter(|q| q.stage == Stage::Downloading)
      .map(|q| q.progress)
      .sum();
    v.stage = "preparing".into();
    v.done = ready;
    v.total = total;
    v.percent = (40.0 + 60.0 * (ready as f32 + partial * 0.8) / total as f32).min(99.0) as u8;
  } else if total > 0 {
    v.stage = "ready".into();
    v.done = ready;
    v.total = total;
    v.percent = 100;
  } else if st.last_error.is_some() && !st.want_browser_fetch {
    v.stage = "error".into();
  } else if (enabled && st.want_browser_fetch) || !st.check_user.is_empty() {
    v.stage = if browser_open {
      "checking"
    } else {
      "open_profile"
    }
    .into();
    v.percent = if browser_open { 3 } else { 0 };
  } else {
    v.stage = "idle".into();
  }
  v
}

fn db_path() -> PathBuf {
  crate::app_dirs::data_dir().join("multiface-repost.json")
}

fn with_db<R>(f: impl FnOnce(&mut Db) -> R) -> R {
  let mut guard = DB.lock().unwrap_or_else(|p| p.into_inner());
  if guard.is_none() {
    *guard = Some(
      std::fs::read_to_string(db_path())
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default(),
    );
  }
  let db = guard.as_mut().expect("loaded");
  let r = f(db);
  if let Ok(bytes) = serde_json::to_vec_pretty(db) {
    let tmp = db_path().with_extension("json.tmp");
    if std::fs::write(&tmp, bytes).is_ok() {
      let _ = std::fs::rename(tmp, db_path());
    }
  }
  r
}

fn read_db<R>(f: impl FnOnce(&Db) -> R) -> R {
  let mut guard = DB.lock().unwrap_or_else(|p| p.into_inner());
  if guard.is_none() {
    *guard = Some(
      std::fs::read_to_string(db_path())
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default(),
    );
  }
  f(guard.as_ref().expect("loaded"))
}

fn update_item(profile_id: &str, item_id: &str, f: impl FnOnce(&mut QueueItem)) {
  with_db(|db| {
    if let Some(q) = db
      .state
      .get_mut(profile_id)
      .and_then(|s| s.queue.iter_mut().find(|q| q.id == item_id))
    {
      f(q);
    }
  });
}

// --------------------------------------------------------------- commands

impl RepostView {
  #[cfg_attr(not(windows), allow(dead_code))]
  pub fn enabled(&self) -> bool {
    self.settings.enabled
  }
}

#[derive(Serialize)]
pub struct RepostView {
  settings: RepostSettings,
  pub queue: Vec<QueueItem>,
  folder: String,
  known_posts: usize,
  last_fetch: u64,
  busy: bool,
  last_error: Option<String>,
  progress: ProgressView,
  account: Option<AccountCheck>,
}

/// Where videos go when no folder was chosen: the user's Videos folder.
pub fn default_root() -> String {
  dirs::video_dir()
    .or_else(dirs::home_dir)
    .map(|p| p.to_string_lossy().into_owned())
    .unwrap_or_default()
}

fn root_of(global: &Global) -> String {
  if global.root.trim().is_empty() {
    default_root()
  } else {
    global.root.trim().to_string()
  }
}

fn folder_for(global: &Global, s: &RepostSettings) -> Option<PathBuf> {
  let root = root_of(global);
  if root.is_empty() || s.username.trim().is_empty() {
    return None;
  }
  Some(
    PathBuf::from(root)
      .join("MultiFace Videos")
      .join(repost::folder_name(s.source, &s.username)),
  )
}

fn is_busy(profile_id: &str) -> bool {
  BUSY
    .lock()
    .ok()
    .and_then(|b| b.as_ref().map(|s| s.contains(profile_id)))
    .unwrap_or(false)
}

#[tauri::command]
pub fn multiface_repost_get(profile_id: String) -> RepostView {
  read_db(|db| {
    let settings = db.profiles.get(&profile_id).cloned().unwrap_or_default();
    let st = db.state.get(&profile_id).cloned().unwrap_or_default();
    let progress = progress_view(&profile_id, &st, settings.enabled);
    RepostView {
      folder: folder_for(&db.global, &settings)
        .map(|p| p.to_string_lossy().into_owned())
        .unwrap_or_default(),
      settings,
      queue: st.queue,
      known_posts: st.items.len(),
      last_fetch: st.last_fetch,
      busy: is_busy(&profile_id),
      last_error: st.last_error.clone(),
      progress,
      account: st.account.clone(),
    }
  })
}

#[tauri::command]
pub fn multiface_repost_set(profile_id: String, mut settings: RepostSettings) -> RepostView {
  // People paste the profile link; keep just the username.
  settings.username = repost::normalize_username(&settings.username);
  with_db(|db| {
    let changed_account = db
      .profiles
      .get(&profile_id)
      .map(|old| old.username != settings.username || old.source != settings.source)
      .unwrap_or(false);
    if changed_account {
      // A new account starts from nothing; the old one's history is not its.
      // Keep the extension's token: the running browser still uses it.
      let (token, account) = db
        .state
        .get(&profile_id)
        .map(|s| (s.token.clone(), s.account.clone()))
        .unwrap_or_default();
      db.state.insert(
        profile_id.clone(),
        ProfileState {
          token,
          account: account.filter(|a| a.username == settings.username),
          want_browser_fetch: true,
          ..Default::default()
        },
      );
    }
    db.profiles.insert(profile_id.clone(), settings.clone());
  });
  if settings.enabled {
    let mut links: Vec<(&str, &str)> = Vec::new();
    if settings.youtube {
      links.push(("YouTube upload", "https://www.youtube.com/upload"));
    }
    if settings.facebook {
      links.push((
        "Facebook reel",
        "https://business.facebook.com/latest/reels_composer",
      ));
    }
    let folder = read_db(|db| folder_for(&db.global, &settings));
    if let Some(f) = &folder {
      let _ = std::fs::create_dir_all(f);
    }
    crate::multiface::ensure_start_links(&profile_id, &links, folder.as_deref());
  }
  multiface_repost_get(profile_id)
}

#[derive(Serialize)]
pub struct GlobalView {
  root: String,
  groq_keys: Vec<GroqKey>,
  groq_model: String,
  shortcut: String,
  ffmpeg_installed: bool,
}

#[tauri::command]
pub fn multiface_repost_global_get() -> GlobalView {
  read_db(|db| GlobalView {
    root: root_of(&db.global),
    groq_keys: db.global.groq_keys.clone(),
    groq_model: db.global.groq_model.clone(),
    shortcut: db.global.shortcut.clone(),
    ffmpeg_installed: ffmpeg_path("ffmpeg").exists(),
  })
}

#[tauri::command]
pub fn multiface_repost_global_set(
  root: String,
  groq_model: String,
  shortcut: String,
) -> GlobalView {
  with_db(|db| {
    db.global.root = root.trim().to_string();
    db.global.groq_model = groq_model.trim().to_string();
    db.global.shortcut = shortcut.trim().to_string();
  });
  multiface_repost_global_get()
}

fn keys_path() -> PathBuf {
  crate::app_dirs::data_dir()
    .join("multiface-drive")
    .join("groq-keys.dat")
}

fn load_keys() -> Vec<String> {
  crate::vault::open(&keys_path(), MAGIC)
    .ok()
    .flatten()
    .and_then(|s| serde_json::from_str(&s).ok())
    .unwrap_or_default()
}

fn store_keys(keys: &[String]) -> Result<(), String> {
  crate::vault::seal(
    &keys_path(),
    MAGIC,
    &serde_json::to_string(keys).map_err(|e| e.to_string())?,
  )
}

#[tauri::command]
pub fn multiface_groq_add_key(label: String, key: String) -> Result<GlobalView, String> {
  let key = key.trim().to_string();
  if key.is_empty() {
    return Err(err("MULTIFACE_GROQ_KEY_EMPTY"));
  }
  let mut keys = load_keys();
  keys.push(key);
  store_keys(&keys)?;
  with_db(|db| {
    let n = db.global.groq_keys.len() + 1;
    db.global.groq_keys.push(GroqKey {
      label: if label.trim().is_empty() {
        format!("Key {n}")
      } else {
        label.trim().to_string()
      },
      ..Default::default()
    })
  });
  Ok(multiface_repost_global_get())
}

#[tauri::command]
pub fn multiface_groq_remove_key(index: usize) -> Result<GlobalView, String> {
  let mut keys = load_keys();
  if index < keys.len() {
    keys.remove(index);
    store_keys(&keys)?;
  }
  with_db(|db| {
    if index < db.global.groq_keys.len() {
      db.global.groq_keys.remove(index);
    }
  });
  Ok(multiface_repost_global_get())
}

#[tauri::command]
pub async fn multiface_groq_test_key(index: usize) -> Result<Vec<String>, String> {
  let key = load_keys()
    .get(index)
    .cloned()
    .ok_or_else(|| err("MULTIFACE_GROQ_KEY_EMPTY"))?;
  groq_models(&key).await
}

#[tauri::command]
pub fn multiface_repost_mark(
  profile_id: String,
  item_id: String,
  destination: Destination,
  uploaded: bool,
) -> RepostView {
  with_db(|db| {
    let enabled = db
      .profiles
      .get(&profile_id)
      .map(|s| s.destinations())
      .unwrap_or_default();
    if let Some(st) = db.state.get_mut(&profile_id) {
      if let Some(q) = st.queue.iter_mut().find(|q| q.id == item_id) {
        q.uploaded.retain(|d| *d != destination);
        if uploaded {
          q.uploaded.push(destination);
        }
        let up: HashSet<Destination> = q.uploaded.iter().copied().collect();
        if repost::remaining(&enabled, &up).is_empty() {
          st.done.insert(item_id.clone());
        } else {
          st.done.remove(&item_id);
        }
      }
    }
  });
  multiface_repost_get(profile_id)
}

/// Picks a title from the three Groq options: it becomes the file name, which
/// YouTube uses as the title.
#[tauri::command]
pub fn multiface_repost_choose_title(
  profile_id: String,
  item_id: String,
  title: String,
) -> Result<RepostView, String> {
  let mut new_path = None;
  let mut old_path = None;
  update_item(&profile_id, &item_id, |q| {
    if let Some(file) = &q.file {
      let p = PathBuf::from(file);
      let stem = unique_stem(
        p.parent().unwrap_or(Path::new(".")),
        &repost::file_stem(&title, &item_id),
        &p,
      );
      let target = p.with_file_name(format!("{stem}.mp4"));
      old_path = Some(p);
      new_path = Some(target.clone());
      q.file = Some(target.to_string_lossy().into_owned());
    }
    q.title = title.clone();
  });
  if let (Some(a), Some(b)) = (old_path, new_path) {
    if a != b {
      std::fs::rename(&a, &b).map_err(|e| e.to_string())?;
    }
  }
  Ok(multiface_repost_get(profile_id))
}

/// Fetch, pick and prepare now (the app also does this when the profile
/// launches).
#[tauri::command]
pub async fn multiface_repost_refresh(
  profile_id: String,
  force_fetch: bool,
) -> Result<RepostView, String> {
  run_day(&profile_id, force_fetch).await?;
  Ok(multiface_repost_get(profile_id))
}

/// Prepares every Repost profile in the background: when the app starts and
/// again whenever a new day begins, so the videos are ready before a profile
/// is even opened.
pub fn start_daily() {
  tauri::async_runtime::spawn(async move {
    tokio::time::sleep(Duration::from_secs(20)).await;
    let mut last_day = String::new();
    loop {
      if today() != last_day {
        last_day = today();
        let ids: Vec<String> = read_db(|db| {
          db.profiles
            .iter()
            .filter(|(_, s)| s.enabled && !s.username.trim().is_empty())
            .map(|(id, _)| id.clone())
            .collect()
        });
        for id in ids {
          if crate::profile::ProfileManager::instance()
            .find_profile(&id)
            .is_err()
          {
            continue;
          }
          if let Err(e) = run_day(&id, false).await {
            log::warn!("Repost daily prep failed profile={id} err=\"{e}\"");
          }
          // Spread accounts out a little.
          tokio::time::sleep(Duration::from_secs(8)).await;
        }
      }
      tokio::time::sleep(Duration::from_secs(600)).await;
    }
  });
}

/// Called when a profile launches: prepares the day's videos in the
/// background.
pub fn on_launch(profile: &BrowserProfile) {
  let id = profile.id.to_string();
  let enabled = read_db(|db| db.profiles.get(&id).map(|s| s.enabled).unwrap_or(false));
  if !enabled {
    return;
  }
  tauri::async_runtime::spawn(async move {
    // Usually already done by the daily preparation; this catches the rest.
    tokio::time::sleep(Duration::from_secs(2)).await;
    if let Err(e) = run_day(&id, false).await {
      log::warn!("Repost day failed profile={id} err=\"{e}\"");
    }
  });
}

// --------------------------------------------------------------- the day

pub(crate) async fn run_day(profile_id: &str, force_fetch: bool) -> Result<(), String> {
  {
    let mut b = BUSY.lock().unwrap_or_else(|p| p.into_inner());
    let set = b.get_or_insert_with(HashSet::new);
    if !set.insert(profile_id.to_string()) {
      return Ok(());
    }
  }
  let r = run_day_inner(profile_id, force_fetch).await;
  with_db(|db| {
    let st = db.state.entry(profile_id.to_string()).or_default();
    st.last_error = r.as_ref().err().cloned();
  });
  if let Ok(mut b) = BUSY.lock() {
    if let Some(s) = b.as_mut() {
      s.remove(profile_id);
    }
  }
  r
}

async fn run_day_inner(profile_id: &str, force_fetch: bool) -> Result<(), String> {
  let (mut settings, global, st) = read_db(|db| {
    (
      db.profiles.get(profile_id).cloned().unwrap_or_default(),
      db.global.clone(),
      db.state.get(profile_id).cloned().unwrap_or_default(),
    )
  });
  settings.username = repost::normalize_username(&settings.username);
  if settings.username.is_empty() {
    return Err(err("MULTIFACE_REPOST_NO_USERNAME"));
  }
  let folder = folder_for(&global, &settings).ok_or_else(|| err("MULTIFACE_REPOST_NO_FOLDER"))?;
  let profile = ProfileManager::instance()
    .find_profile(profile_id)
    .map_err(|e| e.to_string())?;
  let http = client_for(&profile)?;

  // 1. Fetch: a full crawl once, then the newest pages every few hours.
  let new_day = st.last_pick_day != today();
  let stale = now().saturating_sub(st.last_fetch) > 6 * 3600;
  if force_fetch || stale || st.items.is_empty() {
    let pages = if st.crawled_full {
      DAILY_PAGES
    } else {
      FULL_PAGES
    };
    let _ = pages;
    // The app's own requests are refused; the browser reads the account.
    with_db(|db| {
      db.state
        .entry(profile_id.to_string())
        .or_default()
        .want_browser_fetch = true
    });
    if force_fetch {
      with_db(|db| {
        db.state
          .entry(profile_id.to_string())
          .or_default()
          .last_browser_try = 0
      });
    }
    if st.items.is_empty() {
      return Err(err("MULTIFACE_REPOST_WAIT_BROWSER"));
    }
  }

  // 2. Pick the day's videos once a day.
  if new_day {
    with_db(|db| {
      let s = db.state.entry(profile_id.to_string()).or_default();
      let items: Vec<Item> = s.items.values().cloned().collect();
      let pending: HashSet<String> = s
        .queue
        .iter()
        .filter(|q| !s.done.contains(&q.id))
        .map(|q| q.id.clone())
        .collect();
      let picks = repost::pick(&items, &settings.rule, &s.done, &pending, now());
      // Finished items leave the queue; unfinished ones stay as pending.
      s.queue.retain(|q| !s.done.contains(&q.id));
      for id in picks {
        let Some(it) = s.items.get(&id).cloned() else {
          continue;
        };
        let title = repost::title_from_caption(&it.caption, 100);
        s.queue.push(QueueItem {
          id: id.clone(),
          caption: it.caption.clone(),
          thumb: s.thumbs.get(&id).cloned().unwrap_or_default(),
          video_url: s.video_urls.get(&id).cloned().unwrap_or_default(),
          views: it.views,
          likes: it.likes,
          posted_at: it.posted_at,
          duration_s: it.duration_s,
          picked_day: today(),
          stage: Stage::Waiting,
          progress: 0.0,
          error: None,
          file: None,
          titles: vec![title.clone()],
          title: title.clone(),
          youtube_description: repost::clean_caption(&it.caption),
          facebook_title: title,
          facebook_description: repost::clean_caption(&it.caption),
          hashtags: repost::hashtags(&it.caption),
          uploaded: Vec::new(),
          checker_ok: false,
          thumb_file: None,
          browser_download: false,
        });
      }
      s.last_pick_day = today();
    });
  }

  // 3. Prepare every item not ready yet.
  let todo: Vec<QueueItem> = read_db(|db| {
    db.state
      .get(profile_id)
      .map(|s| {
        s.queue
          .iter()
          .filter(|q| q.stage != Stage::Ready && !(q.browser_download && q.stage != Stage::Failed))
          .cloned()
          .collect()
      })
      .unwrap_or_default()
  });
  std::fs::create_dir_all(&folder).map_err(|e| e.to_string())?;
  for q in todo {
    if let Err(e) = prepare(profile_id, &settings, &http, &folder, q.clone()).await {
      log::warn!("Repost item failed profile={profile_id} err=\"{e}\"");
      update_item(profile_id, &q.id, |x| {
        x.stage = Stage::Failed;
        x.error = Some(e.clone());
      });
    }
  }
  Ok(())
}

fn client_for(profile: &BrowserProfile) -> Result<reqwest::Client, String> {
  let mut b = reqwest::Client::builder()
    .user_agent(UA)
    .timeout(Duration::from_secs(120))
    .connect_timeout(Duration::from_secs(20));
  if let Some(px) = profile
    .proxy_id
    .as_deref()
    .and_then(|id| PROXY_MANAGER.get_proxy_settings_by_id(id))
  {
    if crate::xray::is_xray_proxy_type(&px.proxy_type) {
      return Err(err("MULTIFACE_REPOST_PROXY_UNSUPPORTED"));
    }
    let url = ProxyManager::build_proxy_url(&px);
    b = b.proxy(reqwest::Proxy::all(url).map_err(|e| e.to_string())?);
  }
  b.build().map_err(|e| e.to_string())
}

fn cookie_cache_path(profile_id: &str, domain: &str) -> PathBuf {
  crate::app_dirs::data_dir()
    .join("multiface-drive")
    .join("cookies")
    .join(format!("{}-{}.dat", profile_id, domain.replace('.', "_")))
}

const COOKIE_MAGIC: &[u8; 6] = b"MFCKE1";

/// Keeps the newest sign-in cookies of a site for a profile (sealed on this
/// PC), so fetching works while the browser has its cookie file locked.
pub fn remember_cookies(profile_id: &str, domain: &str, header: &str) {
  if header.trim().is_empty() {
    return;
  }
  let path = cookie_cache_path(profile_id, domain);
  if let Some(dir) = path.parent() {
    let _ = std::fs::create_dir_all(dir);
  }
  let _ = crate::vault::seal(&path, COOKIE_MAGIC, header);
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct AccountCheck {
  found: bool,
  username: String,
  full_name: String,
  posts: u64,
  is_private: bool,
  followed: bool,
  error: Option<String>,
  /// What Instagram/TikTok answered, for the log only.
  #[serde(skip_serializing)]
  detail: String,
}

/// Looks the source account up right away, so the person sees it was found.
#[tauri::command]
pub async fn multiface_repost_check_account(
  profile_id: String,
  source: Source,
  username: String,
) -> AccountCheck {
  // Instagram and TikTok answer the app's own requests with "not found" or
  // nothing, so the profile's browser looks the account up (see `job`).
  let _ = source;
  let user = repost::normalize_username(&username);
  if user.is_empty() {
    return AccountCheck {
      error: Some(err("MULTIFACE_REPOST_NO_USERNAME")),
      ..Default::default()
    };
  }
  with_db(|db| {
    let st = db.state.entry(profile_id.clone()).or_default();
    if let Some(a) = st.account.as_ref().filter(|a| a.username == user) {
      return a.clone();
    }
    if st.check_user != user {
      st.check_user = user.clone();
      st.last_check_try = 0;
    }
    AccountCheck {
      username: user,
      error: Some(err("MULTIFACE_REPOST_CHECK_IN_BROWSER")),
      ..Default::default()
    }
  })
}

/// The browser's answer for the "Found" line.
pub fn browser_account(profile_id: &str, mut a: AccountCheck) {
  a.username = repost::normalize_username(&a.username);
  if a.found {
    log::info!(
      "Repost account found profile={profile_id} posts={}",
      a.posts
    );
  } else {
    log::warn!(
      "Repost account not found profile={profile_id} err={} detail=\"{}\"",
      a.error.as_deref().unwrap_or(""),
      a.detail.chars().take(200).collect::<String>()
    );
  }
  a.detail.clear();
  if live(|l| {
    l.progress
      .get(profile_id)
      .is_some_and(|p| p.stage == "checking")
  }) {
    clear_browser_progress(profile_id);
  }
  with_db(|db| {
    let st = db.state.entry(profile_id.to_string()).or_default();
    if st.check_user == a.username {
      st.check_user.clear();
    }
    st.account = Some(a);
  });
}

fn store_fetched(profile_id: &str, fetched: Vec<Fetched>) {
  with_db(|db| {
    let s = db.state.entry(profile_id.to_string()).or_default();
    for f in fetched {
      s.video_urls.insert(f.item.id.clone(), f.video_url);
      s.thumbs.insert(f.item.id.clone(), f.thumb);
      s.items.insert(f.item.id.clone(), f.item);
    }
    s.crawled_full = true;
    s.last_fetch = now();
    s.want_browser_fetch = false;
  });
}

/// One post as the profile's extension read it in the browser.
#[derive(Deserialize)]
pub struct BrowserItem {
  id: String,
  #[serde(default)]
  posted_at: u64,
  #[serde(default)]
  views: u64,
  #[serde(default)]
  likes: u64,
  #[serde(default)]
  comments: u64,
  #[serde(default)]
  shares: u64,
  #[serde(default)]
  duration_s: f64,
  #[serde(default)]
  caption: String,
  video_url: String,
  #[serde(default)]
  thumb: String,
}

/// Only when asked (a new account, a new day, the button), and never twice
/// within a minute: reading the account over and over gets it rate-limited.
fn wants_browser_read(st: &ProfileState, now: u64) -> bool {
  st.want_browser_fetch && now.saturating_sub(st.last_browser_try) >= 60
}

/// The browser took a job that reads the account: note when.
pub fn job_taken(profile_id: &str, job: &Value) {
  if !job["check"].is_null() {
    with_db(|db| {
      db.state
        .entry(profile_id.to_string())
        .or_default()
        .last_check_try = now()
    });
  }
  if !job["fetch"].is_null() {
    with_db(|db| {
      db.state
        .entry(profile_id.to_string())
        .or_default()
        .last_browser_try = now()
    });
    log::info!("Repost browser read started profile={profile_id}");
  }
}

/// Whether a job asks the browser for anything.
pub fn job_has_work(job: &Value) -> bool {
  !job["check"].is_null()
    || !job["fetch"].is_null()
    || job["downloads"].as_array().is_some_and(|d| !d.is_empty())
}

/// What the profile's extension should do now in the open browser.
pub fn browser_job(profile_id: &str) -> Value {
  read_db(|db| {
    let st = db.state.get(profile_id);
    let saved = db.profiles.get(profile_id);
    let source = saved.map(|s| s.source).unwrap_or_default();
    let check = st
      .filter(|x| now().saturating_sub(x.last_check_try) >= 20)
      .map(|x| x.check_user.clone())
      .filter(|u| !u.is_empty())
      .map(|u| serde_json::json!({ "source": source, "username": u }));
    let Some(s) = saved.filter(|s| s.enabled) else {
      return serde_json::json!({ "check": check });
    };
    let fetch = st.is_some_and(|x| wants_browser_read(x, now()));
    let downloads: Vec<Value> = st
      .map(|x| {
        x.queue
          .iter()
          .filter(|q| q.browser_download && q.stage != Stage::Ready && !q.video_url.is_empty())
          .map(|q| serde_json::json!({ "id": q.id, "url": q.video_url, "thumb": q.thumb }))
          .collect()
      })
      .unwrap_or_default();
    let pages = if st.map(|x| x.crawled_full).unwrap_or(false) {
      DAILY_PAGES
    } else {
      FULL_PAGES
    };
    serde_json::json!({
      "check": check,
      "fetch": if fetch && !s.username.trim().is_empty() {
        serde_json::json!({ "source": s.source, "username": repost::normalize_username(&s.username), "pages": pages })
      } else { Value::Null },
      "downloads": downloads,
    })
  })
}

/// Posts read by the extension; then the day's videos are picked and
/// prepared.
pub fn browser_items(profile_id: &str, items: Vec<BrowserItem>) {
  let fetched: Vec<Fetched> = items
    .into_iter()
    .filter(|i| !i.id.is_empty() && !i.video_url.is_empty())
    .map(|i| Fetched {
      item: Item {
        id: i.id,
        posted_at: i.posted_at,
        views: i.views,
        likes: i.likes,
        comments: i.comments,
        shares: i.shares,
        duration_s: i.duration_s,
        caption: i.caption,
      },
      video_url: i.video_url,
      thumb: i.thumb,
    })
    .collect();
  if fetched.is_empty() {
    with_db(|db| {
      db.state
        .entry(profile_id.to_string())
        .or_default()
        .last_error = Some(err("MULTIFACE_REPOST_NOTHING_FOUND"))
    });
    return;
  }
  store_fetched(profile_id, fetched);
  clear_browser_progress(profile_id);
  let id = profile_id.to_string();
  tauri::async_runtime::spawn(async move {
    // Wait for a run already going for this profile, then pick and prepare.
    for _ in 0..120 {
      let busy = BUSY
        .lock()
        .map(|b| b.as_ref().is_some_and(|s| s.contains(&id)))
        .unwrap_or(false);
      if !busy {
        break;
      }
      tokio::time::sleep(Duration::from_secs(2)).await;
    }
    if let Err(e) = run_day(&id, false).await {
      log::warn!("Repost day failed profile={id} err=\"{e}\"");
    }
  });
}

/// The extension could not read the account either.
pub fn browser_fetch_failed(profile_id: &str, reason: &str) {
  clear_browser_progress(profile_id);
  log::warn!("Repost browser read failed profile={profile_id} reason={reason}");
  let code = match reason {
    "not_signed_in" => "MULTIFACE_REPOST_NOT_SIGNED_IN",
    "not_found" => "MULTIFACE_REPOST_ACCOUNT_NOT_FOUND",
    "private" => "MULTIFACE_REPOST_PRIVATE",
    "empty" => "MULTIFACE_REPOST_NOTHING_FOUND",
    _ => "MULTIFACE_REPOST_FETCH_BLOCKED",
  };
  with_db(|db| {
    let st = db.state.entry(profile_id.to_string()).or_default();
    st.last_error = Some(err(code));
    st.want_browser_fetch = false;
  });
}

/// Where a browser-downloaded video is written before cleaning.
pub fn raw_path(item_id: &str) -> PathBuf {
  crate::app_dirs::cache_dir()
    .join("multiface-repost")
    .join(format!("{}.download", sha_hex(item_id)))
}

/// A video the browser downloaded: clean, check, and make it ready.
pub fn browser_video_done(profile_id: &str, item_id: &str) {
  let pid = profile_id.to_string();
  let iid = item_id.to_string();
  tauri::async_runtime::spawn(async move {
    let (settings, global, q) = read_db(|db| {
      (
        db.profiles.get(&pid).cloned().unwrap_or_default(),
        db.global.clone(),
        db.state
          .get(&pid)
          .and_then(|s| s.queue.iter().find(|q| q.id == iid).cloned()),
      )
    });
    let (Some(folder), Some(q)) = (folder_for(&global, &settings), q) else {
      return;
    };
    let _ = std::fs::create_dir_all(&folder);
    if let Err(e) = finish(&pid, &folder, &q, &raw_path(&iid)).await {
      update_item(&pid, &iid, |x| {
        x.stage = Stage::Failed;
        x.error = Some(e.clone());
      });
    }
  });
}

struct Fetched {
  item: Item,
  video_url: String,
  thumb: String,
}

// ---------------------------------------------------------- prepare a file

fn unique_stem(dir: &Path, stem: &str, keep: &Path) -> String {
  let mut s = stem.to_string();
  let mut n = 2;
  loop {
    let p = dir.join(format!("{s}.mp4"));
    if !p.exists() || p == keep {
      return s;
    }
    s = format!("{stem} ({n})");
    n += 1;
  }
}

async fn prepare(
  profile_id: &str,
  settings: &RepostSettings,
  http: &reqwest::Client,
  folder: &Path,
  q: QueueItem,
) -> Result<(), String> {
  if q.video_url.is_empty() {
    return Err(err("MULTIFACE_REPOST_NO_VIDEO"));
  }
  // Captions first (quick, and the file is named after the title).
  if q.titles.len() < 2 {
    if let Some(c) = groq_captions(&q.caption, settings).await {
      update_item(profile_id, &q.id, |x| {
        x.titles = c.titles.clone();
        x.title = c.titles.first().cloned().unwrap_or_else(|| x.title.clone());
        x.youtube_description = c.youtube_description.clone();
        x.facebook_title = c.facebook_title.clone();
        x.facebook_description = c.facebook_description.clone();
      });
    }
  }
  // Download to a temporary name outside the folder people look at.
  update_item(profile_id, &q.id, |x| {
    x.stage = Stage::Downloading;
    x.progress = 0.0;
    x.error = None;
  });
  let tmp_dir = crate::app_dirs::cache_dir().join("multiface-repost");
  std::fs::create_dir_all(&tmp_dir).map_err(|e| e.to_string())?;
  let raw = tmp_dir.join(format!("{}.download", sha_hex(&q.id)));
  let referer = if q.id.starts_with("tt_") {
    "https://www.tiktok.com/"
  } else {
    "https://www.instagram.com/"
  };
  let resp = http
    .get(&q.video_url)
    .header("referer", referer)
    .send()
    .await;
  let mut resp = match resp {
    Ok(r) if r.status().is_success() => r,
    _ => {
      // The open browser downloads it instead.
      let _ = std::fs::remove_file(&raw);
      update_item(profile_id, &q.id, |x| {
        x.browser_download = true;
        x.stage = Stage::Waiting;
        x.error = None;
      });
      return Ok(());
    }
  };
  let total = resp.content_length().unwrap_or(0);
  let mut got: u64 = 0;
  {
    use std::io::Write;
    let mut f = std::fs::File::create(&raw).map_err(|e| e.to_string())?;
    let mut last = 0.0f32;
    while let Some(chunk) = resp.chunk().await.map_err(|e| e.to_string())? {
      f.write_all(&chunk).map_err(|e| e.to_string())?;
      got += chunk.len() as u64;
      if total > 0 {
        let p = got as f32 / total as f32;
        if p - last > 0.02 {
          last = p;
          update_item(profile_id, &q.id, |x| x.progress = p);
        }
      }
    }
  }

  if !q.thumb.is_empty() {
    if let Ok(r) = http.get(&q.thumb).header("referer", referer).send().await {
      if let Ok(b) = r.bytes().await {
        let t = tmp_dir.join(format!("{}.jpg", sha_hex(&q.id)));
        if std::fs::write(&t, &b).is_ok() {
          update_item(profile_id, &q.id, |x| {
            x.thumb_file = Some(t.to_string_lossy().into_owned())
          });
        }
      }
    }
  }

  finish(profile_id, folder, &q, &raw).await
}

/// Cleans a downloaded video, checks it, and puts it in the folder as ready.
async fn finish(profile_id: &str, folder: &Path, q: &QueueItem, raw: &Path) -> Result<(), String> {
  let tmp_dir = crate::app_dirs::cache_dir().join("multiface-repost");
  let title = read_db(|db| {
    db.state
      .get(profile_id)
      .and_then(|s| s.queue.iter().find(|x| x.id == q.id))
      .map(|x| x.title.clone())
      .unwrap_or_default()
  });
  // Clean, then check: a file the checker fails never reaches the folder.
  update_item(profile_id, &q.id, |x| {
    x.stage = Stage::Cleaning;
    x.progress = 1.0;
  });
  let ffmpeg = ensure_ffmpeg().await?;
  let ffprobe = ffmpeg_path("ffprobe");
  let stem = unique_stem(folder, &repost::file_stem(&title, &q.id), Path::new(""));
  let out = folder.join(format!("{stem}.mp4"));
  let creation = chrono::Utc::now()
    .format("%Y-%m-%dT%H:%M:%S%.6fZ")
    .to_string();
  let codec = probe_codec(&ffprobe, raw);
  let staged = tmp_dir.join(format!("{}.mp4", sha_hex(&q.id)));
  let mut args = repost::clean_args(
    &raw.to_string_lossy(),
    &staged.to_string_lossy(),
    &title,
    &creation,
  );
  if codec.as_deref() == Some("h264") {
    // Encoder names and settings some apps hide inside the video itself.
    let at = args.len() - 1;
    args.insert(at, "-bsf:v".into());
    args.insert(at + 1, "filter_units=remove_types=6".into());
  }
  run_hidden(&ffmpeg, &args)?;
  let _ = std::fs::remove_file(raw);
  let probe = run_hidden_output(
    &ffprobe,
    &[
      "-v",
      "error",
      "-show_format",
      "-show_streams",
      "-show_chapters",
      "-of",
      "json",
    ]
    .iter()
    .map(|s| s.to_string())
    .chain([staged.to_string_lossy().into_owned()])
    .collect::<Vec<_>>(),
  )?;
  let leaks = repost::check_probe(&probe, &title, &creation)?;
  let hidden = scan_for_names(&staged, &title);
  if !leaks.is_empty() || !hidden.is_empty() {
    let _ = std::fs::remove_file(&staged);
    let what: Vec<String> = leaks.iter().map(|l| l.key.clone()).chain(hidden).collect();
    log::warn!(
      "Repost checker failed profile={profile_id} keys={}",
      what.join(",")
    );
    update_item(profile_id, &q.id, |x| {
      x.stage = Stage::Failed;
      x.checker_ok = false;
      x.error = Some(format!("Checker: {}", what.join(", ")));
    });
    return Ok(());
  }
  std::fs::rename(&staged, &out)
    .or_else(|_| {
      std::fs::copy(&staged, &out)
        .map(|_| ())
        .and_then(|_| std::fs::remove_file(&staged))
    })
    .map_err(|e| e.to_string())?;
  update_item(profile_id, &q.id, |x| {
    x.stage = Stage::Ready;
    x.checker_ok = true;
    x.file = Some(out.to_string_lossy().into_owned());
  });
  Ok(())
}

fn sha_hex(s: &str) -> String {
  Sha256::digest(s.as_bytes())
    .iter()
    .take(12)
    .map(|b| format!("{b:02x}"))
    .collect()
}

/// Names that would tell where a file came from, looked for in the first
/// and last megabytes, where containers and encoders put them.
fn scan_for_names(file: &Path, title: &str) -> Vec<String> {
  use std::io::{Read, Seek, SeekFrom};
  let Ok(mut f) = std::fs::File::open(file) else {
    return Vec::new();
  };
  let len = f.metadata().map(|m| m.len()).unwrap_or(0);
  let mut buf = Vec::new();
  let mut head = vec![0u8; 1 << 20];
  let n = f.read(&mut head).unwrap_or(0);
  buf.extend_from_slice(&head[..n]);
  if len > (2 << 20) && f.seek(SeekFrom::End(-(1 << 20))).is_ok() {
    let mut tail = vec![0u8; 1 << 20];
    let n = f.read(&mut tail).unwrap_or(0);
    buf.extend_from_slice(&tail[..n]);
  }
  let lower = String::from_utf8_lossy(&buf).to_lowercase();
  [
    "instagram",
    "tiktok",
    "bytedance",
    "iphone",
    "com.apple",
    "x264 - core",
    "googledrive",
    "iso6709",
  ]
  .iter()
  .filter(|w| lower.contains(*w) && !title.to_lowercase().contains(*w))
  .map(|w| format!("hidden:{w}"))
  .collect()
}

fn hidden_cmd(exe: &Path) -> std::process::Command {
  let mut cmd = std::process::Command::new(exe);
  #[cfg(windows)]
  {
    use std::os::windows::process::CommandExt;
    cmd.creation_flags(0x0800_0000);
  }
  cmd.stdin(std::process::Stdio::null());
  cmd
}

fn run_hidden(exe: &Path, args: &[String]) -> Result<(), String> {
  let out = hidden_cmd(exe)
    .args(args)
    .output()
    .map_err(|e| e.to_string())?;
  if !out.status.success() {
    let tail: String = String::from_utf8_lossy(&out.stderr)
      .chars()
      .rev()
      .take(300)
      .collect::<String>()
      .chars()
      .rev()
      .collect();
    return Err(format!("ffmpeg: {tail}"));
  }
  Ok(())
}

fn run_hidden_output(exe: &Path, args: &[String]) -> Result<String, String> {
  let out = hidden_cmd(exe)
    .args(args)
    .output()
    .map_err(|e| e.to_string())?;
  Ok(String::from_utf8_lossy(&out.stdout).into_owned())
}

fn probe_codec(ffprobe: &Path, file: &Path) -> Option<String> {
  let s = run_hidden_output(
    ffprobe,
    &[
      "-v".into(),
      "error".into(),
      "-select_streams".into(),
      "v:0".into(),
      "-show_entries".into(),
      "stream=codec_name".into(),
      "-of".into(),
      "csv=p=0".into(),
      file.to_string_lossy().into_owned(),
    ],
  )
  .ok()?;
  Some(s.trim().to_string()).filter(|s| !s.is_empty())
}

// ----------------------------------------------------------------- ffmpeg

fn ffmpeg_path(name: &str) -> PathBuf {
  let exe = if cfg!(windows) {
    format!("{name}.exe")
  } else {
    name.to_string()
  };
  crate::app_dirs::data_dir()
    .join("multiface-tools")
    .join(exe)
}

/// ffmpeg from gyan.dev (the build ffmpeg.org links for Windows), checked
/// against its published SHA-256. Other systems use the one on PATH.
async fn ensure_ffmpeg() -> Result<PathBuf, String> {
  let ffmpeg = ffmpeg_path("ffmpeg");
  if ffmpeg.exists() && ffmpeg_path("ffprobe").exists() {
    return Ok(ffmpeg);
  }
  if !cfg!(windows) {
    return Ok(PathBuf::from("ffmpeg"));
  }
  let base = "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip";
  let http = reqwest::Client::new();
  let expected = http
    .get(format!("{base}.sha256"))
    .send()
    .await
    .map_err(|e| e.to_string())?
    .text()
    .await
    .map_err(|e| e.to_string())?
    .split_whitespace()
    .next()
    .unwrap_or("")
    .to_lowercase();
  let bytes = http
    .get(base)
    .send()
    .await
    .map_err(|e| e.to_string())?
    .bytes()
    .await
    .map_err(|e| e.to_string())?;
  let got: String = Sha256::digest(&bytes)
    .iter()
    .map(|b| format!("{b:02x}"))
    .collect();
  if expected.len() != 64 || got != expected {
    return Err(err("MULTIFACE_REPOST_FFMPEG_CHECKSUM"));
  }
  let mut zip = zip::ZipArchive::new(std::io::Cursor::new(bytes)).map_err(|e| e.to_string())?;
  let dir = ffmpeg.parent().map(Path::to_path_buf).unwrap_or_default();
  std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
  for i in 0..zip.len() {
    let mut entry = zip.by_index(i).map_err(|e| e.to_string())?;
    let name = entry.name().map(|n| n.to_string()).unwrap_or_default();
    let file = name.rsplit('/').next().unwrap_or("").to_string();
    if file == "ffmpeg.exe" || file == "ffprobe.exe" {
      let target = dir.join(&file);
      let tmp = target.with_extension("part");
      let mut out = std::fs::File::create(&tmp).map_err(|e| e.to_string())?;
      std::io::copy(&mut entry, &mut out).map_err(|e| e.to_string())?;
      drop(out);
      std::fs::rename(&tmp, &target).map_err(|e| e.to_string())?;
    }
  }
  if !ffmpeg.exists() {
    return Err(err("MULTIFACE_REPOST_FFMPEG_CHECKSUM"));
  }
  log::info!("ffmpeg installed");
  Ok(ffmpeg)
}

// ------------------------------------------------------------------- Groq

struct Captions {
  titles: Vec<String>,
  youtube_description: String,
  facebook_title: String,
  facebook_description: String,
}

async fn groq_models(key: &str) -> Result<Vec<String>, String> {
  let resp = reqwest::Client::new()
    .get("https://api.groq.com/openai/v1/models")
    .bearer_auth(key)
    .send()
    .await
    .map_err(|e| e.to_string())?;
  if !resp.status().is_success() {
    return Err(err("MULTIFACE_GROQ_KEY_BAD"));
  }
  let v: Value = resp.json().await.map_err(|e| e.to_string())?;
  let mut ids: Vec<String> = v
    .get("data")
    .and_then(|d| d.as_array())
    .into_iter()
    .flatten()
    .filter_map(|m| m.get("id").and_then(|i| i.as_str()).map(str::to_string))
    .filter(|id| {
      let l = id.to_lowercase();
      !(l.contains("whisper") || l.contains("tts") || l.contains("guard") || l.contains("orpheus"))
    })
    .collect();
  ids.sort();
  Ok(ids)
}

/// Better titles and descriptions from Groq, trying each saved key in turn.
/// `None` (no keys, every key resting, or a bad answer) keeps the cleaned
/// caption, so the panel never waits on Groq.
async fn groq_captions(caption: &str, s: &RepostSettings) -> Option<Captions> {
  let keys = load_keys();
  if keys.is_empty() || caption.trim().is_empty() {
    return None;
  }
  let (meta, model) = read_db(|db| (db.global.groq_keys.clone(), db.global.groq_model.clone()));
  let clean = repost::clean_caption(caption);
  let lang = if s.language.trim().is_empty() {
    "the same language as the caption".to_string()
  } else {
    s.language.trim().to_string()
  };
  let style = if s.style.trim().is_empty() {
    "general".to_string()
  } else {
    s.style.trim().to_string()
  };
  let prompt = format!(
    "You write titles and descriptions for re-posting a short video from the channel owner's own Instagram/TikTok to their YouTube and Facebook.\n\
     Channel style: {style}. Write in {lang}.\n\
     Rules: no Instagram/TikTok wording (no 'link in bio', no @mentions, no #fyp). Titles under 90 characters, clear, searchable, no clickbait lies, no emojis spam (max 1). Keep useful hashtags only at the end of descriptions (max 5).\n\
     Answer only JSON: {{\"titles\":[3 different YouTube titles],\"youtube_description\":\"...\",\"facebook_title\":\"...\",\"facebook_description\":\"...\"}}\n\n\
     Caption:\n{clean}"
  );
  for (i, key) in keys.iter().enumerate() {
    if meta
      .get(i)
      .map(|m| m.resting_until > now())
      .unwrap_or(false)
    {
      continue;
    }
    let mut use_model = model.clone();
    if use_model.is_empty() {
      let models = groq_models(key).await.unwrap_or_default();
      use_model = models
        .iter()
        .find(|m| m.contains("gpt-oss-120b"))
        .or_else(|| {
          models
            .iter()
            .find(|m| m.contains("llama") && m.contains("70b"))
        })
        .or_else(|| models.first())
        .cloned()
        .unwrap_or_default();
      if use_model.is_empty() {
        continue;
      }
    }
    let body = serde_json::json!({
      "model": use_model,
      "messages": [{"role": "user", "content": prompt}],
      "temperature": 0.7,
      "response_format": {"type": "json_object"},
    });
    let resp = reqwest::Client::new()
      .post("https://api.groq.com/openai/v1/chat/completions")
      .bearer_auth(key)
      .timeout(Duration::from_secs(60))
      .json(&body)
      .send()
      .await;
    let Ok(resp) = resp else { continue };
    let status = resp.status().as_u16();
    if status == 429 || status == 401 || status == 403 {
      let wait = resp
        .headers()
        .get("retry-after")
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(if status == 429 { 600 } else { 86_400 });
      with_db(|db| {
        if let Some(k) = db.global.groq_keys.get_mut(i) {
          k.resting_until = now() + wait;
          k.last_error = Some(if status == 429 {
            "limit".into()
          } else {
            "key rejected".into()
          });
        }
      });
      continue;
    }
    let Ok(v) = resp.json::<Value>().await else {
      continue;
    };
    let Some(text) = v
      .pointer("/choices/0/message/content")
      .and_then(|c| c.as_str())
    else {
      continue;
    };
    let Ok(j) = serde_json::from_str::<Value>(text) else {
      continue;
    };
    let titles: Vec<String> = j
      .get("titles")
      .and_then(|t| t.as_array())
      .into_iter()
      .flatten()
      .filter_map(|t| t.as_str())
      .map(|t| repost::title_from_caption(t, 100))
      .filter(|t| !t.is_empty())
      .take(3)
      .collect();
    if titles.is_empty() {
      continue;
    }
    with_db(|db| {
      if let Some(k) = db.global.groq_keys.get_mut(i) {
        k.last_error = None;
      }
    });
    let s = |k: &str| {
      j.get(k)
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string()
    };
    return Some(Captions {
      facebook_title: Some(s("facebook_title"))
        .filter(|x| !x.is_empty())
        .unwrap_or_else(|| titles[0].clone()),
      youtube_description: Some(s("youtube_description"))
        .filter(|x| !x.is_empty())
        .unwrap_or_else(|| clean.clone()),
      facebook_description: Some(s("facebook_description"))
        .filter(|x| !x.is_empty())
        .unwrap_or_else(|| clean.clone()),
      titles,
    });
  }
  None
}

/// A preview picture as a data URL; only files in MultiFace's own cache.
#[tauri::command]
pub fn multiface_repost_thumb(path: String) -> Option<String> {
  use base64::Engine as _;
  let p = PathBuf::from(&path);
  let cache = crate::app_dirs::cache_dir().join("multiface-repost");
  if !p.starts_with(&cache) || p.extension().and_then(|e| e.to_str()) != Some("jpg") {
    return None;
  }
  let bytes = std::fs::read(p).ok()?;
  Some(format!(
    "data:image/jpeg;base64,{}",
    base64::engine::general_purpose::STANDARD.encode(bytes)
  ))
}

#[cfg(test)]
mod tests {
  use super::*;

  // The exact shapes the extension sends (from a run in Chrome).
  #[test]
  fn browser_messages_parse() {
    let a: AccountCheck = serde_json::from_str(
      r#"{"username":"naimat_majeed","followed":false,"found":true,"full_name":"Naimat","id":"17841400000000001","is_private":false,"posts":0,"detail":"users/web_profile_info/=404 search/topsearch/=200","error":null}"#,
    )
    .unwrap();
    assert!(a.found && a.error.is_none());
    let bad: AccountCheck = serde_json::from_str(
      r#"{"username":"x","error":"{\"code\":\"MULTIFACE_REPOST_ACCOUNT_NOT_FOUND\"}"}"#,
    )
    .unwrap();
    assert!(!bad.found);
    let items: Vec<BrowserItem> = serde_json::from_str(
      r#"[{"caption":"post 0 #fun","comments":1,"duration_s":12.5,"id":"ig_300000000000000001","likes":5,"posted_at":1797000000,"thumb":"https://x/t.jpg","video_url":"https://x/v.mp4","views":0}]"#,
    )
    .unwrap();
    assert_eq!(items[0].id, "ig_300000000000000001");
    let p: BrowserProgress =
      serde_json::from_str(r#"{"stage":"reading","done":1,"total":2,"posts":3}"#).unwrap();
    assert_eq!((p.done, p.total, p.posts), (1, 2, 3));
    let d: BrowserProgress =
      serde_json::from_str(r#"{"stage":"downloading","item":"ig_1","done":266091,"total":300000}"#)
        .unwrap();
    assert_eq!(d.item, "ig_1");
  }

  #[test]
  fn reads_only_when_asked_and_not_in_a_loop() {
    let mut st = ProfileState::default();
    assert!(
      !wants_browser_read(&st, 1000),
      "no items alone is no reason"
    );
    st.want_browser_fetch = true;
    assert!(wants_browser_read(&st, 1000));
    st.last_browser_try = 990;
    assert!(!wants_browser_read(&st, 1000), "not again within a minute");
    assert!(wants_browser_read(&st, 1050));
  }

  #[test]
  fn job_work_detection() {
    assert!(!job_has_work(&serde_json::json!({ "check": null })));
    assert!(!job_has_work(
      &serde_json::json!({ "check": null, "fetch": null, "downloads": [] })
    ));
    assert!(job_has_work(
      &serde_json::json!({ "check": { "username": "a" } })
    ));
    assert!(job_has_work(
      &serde_json::json!({ "downloads": [{ "id": "x" }] })
    ));
  }

  #[test]
  fn progress_reads_the_queue() {
    let mut st = ProfileState::default();
    let pv = progress_view("p-none", &st, true);
    assert_eq!(pv.stage, "idle");
    st.want_browser_fetch = true;
    assert_eq!(progress_view("p-none", &st, true).stage, "open_profile");
    let item = |stage: Stage, progress: f32| QueueItem {
      stage,
      progress,
      ..Default::default()
    };
    st.queue = vec![
      item(Stage::Ready, 1.0),
      item(Stage::Downloading, 0.5),
      item(Stage::Waiting, 0.0),
    ];
    let pv = progress_view("p-none", &st, true);
    assert_eq!((pv.stage.as_str(), pv.done, pv.total), ("preparing", 1, 3));
    assert!(pv.percent > 40 && pv.percent < 100);
    st.queue = vec![item(Stage::Ready, 1.0)];
    assert_eq!(progress_view("p-none", &st, true).percent, 100);
  }
}
