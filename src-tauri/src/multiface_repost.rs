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
const IG_APP_ID: &str = "936619743392459";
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

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "snake_case")]
pub enum Stage {
  Waiting,
  Downloading,
  Cleaning,
  Ready,
  Failed,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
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
      let token = db
        .state
        .get(&profile_id)
        .map(|s| s.token.clone())
        .unwrap_or_default();
      db.state.insert(
        profile_id.clone(),
        ProfileState {
          token,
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
    let fetched = match settings.source {
      Source::Instagram => fetch_instagram(&http, &profile, &settings.username, pages).await,
      Source::Tiktok => fetch_tiktok(&http, &profile, &settings.username).await,
    };
    match fetched {
      Ok(fetched) => store_fetched(profile_id, fetched),
      Err(e) => {
        // Ask the open browser to read it instead (see `browser_items`).
        with_db(|db| {
          db.state
            .entry(profile_id.to_string())
            .or_default()
            .want_browser_fetch = true
        });
        if st.items.is_empty() {
          log::info!("Repost fetch handed to the browser profile={profile_id} err=\"{e}\"");
          return Err(err("MULTIFACE_REPOST_WAIT_BROWSER"));
        }
      }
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

fn cached_cookies(profile_id: &str, domain: &str) -> Option<String> {
  crate::vault::open(&cookie_cache_path(profile_id, domain), COOKIE_MAGIC)
    .ok()
    .flatten()
    .filter(|h| !h.trim().is_empty())
}

/// The site's cookies for this profile: from the profile's cookie file when
/// the browser is closed, otherwise the copy the profile's MultiFace
/// extension sent from the running browser.
fn cookie_header(profile: &BrowserProfile, domain: &str) -> Result<String, String> {
  let id = profile.id.to_string();
  match crate::cookie_manager::CookieManager::read_cookies(&id) {
    Ok(read) => {
      let mut parts = Vec::new();
      for d in read.domains {
        if d.domain.trim_start_matches('.').ends_with(domain) {
          for c in d.cookies {
            parts.push(format!("{}={}", c.name, c.value));
          }
        }
      }
      if parts.is_empty() {
        return cached_cookies(&id, domain).ok_or_else(|| err("MULTIFACE_REPOST_NOT_SIGNED_IN"));
      }
      let header = parts.join("; ");
      remember_cookies(&id, domain, &header);
      Ok(header)
    }
    // The running browser holds its cookie file open.
    Err(_) => cached_cookies(&id, domain).ok_or_else(|| err("MULTIFACE_REPOST_COOKIES_WAIT")),
  }
}

#[derive(Serialize)]
pub struct AccountCheck {
  found: bool,
  username: String,
  full_name: String,
  posts: u64,
  is_private: bool,
  followed: bool,
  error: Option<String>,
}

/// Looks the source account up right away, so the person sees it was found.
#[tauri::command]
pub async fn multiface_repost_check_account(
  profile_id: String,
  source: Source,
  username: String,
) -> AccountCheck {
  let user = repost::normalize_username(&username);
  let mut out = AccountCheck {
    found: false,
    username: user.clone(),
    full_name: String::new(),
    posts: 0,
    is_private: false,
    followed: false,
    error: None,
  };
  if user.is_empty() {
    out.error = Some(err("MULTIFACE_REPOST_NO_USERNAME"));
    return out;
  }
  let profile = match ProfileManager::instance().find_profile(&profile_id) {
    Ok(p) => p,
    Err(e) => {
      out.error = Some(e.to_string());
      return out;
    }
  };
  let http = match client_for(&profile) {
    Ok(h) => h,
    Err(e) => {
      out.error = Some(e);
      return out;
    }
  };
  match source {
    Source::Instagram => {
      let cookies = match cookie_header(&profile, "instagram.com") {
        Ok(c) => c,
        Err(_) => {
          out.error = Some(err("MULTIFACE_REPOST_CHECK_IN_BROWSER"));
          return out;
        }
      };
      let csrf = cookies
        .split("; ")
        .find_map(|c| c.strip_prefix("csrftoken="))
        .unwrap_or("")
        .to_string();
      let resp = http
        .get(format!(
          "https://www.instagram.com/api/v1/users/web_profile_info/?username={user}"
        ))
        .header("cookie", &cookies)
        .header("x-ig-app-id", IG_APP_ID)
        .header("x-csrftoken", &csrf)
        .header("x-requested-with", "XMLHttpRequest")
        .header("referer", format!("https://www.instagram.com/{user}/"))
        .send()
        .await;
      match resp {
        // Instagram answers 404 to callers it doesn't trust too.
        Ok(r) if r.status().as_u16() == 404 => {
          out.error = Some(err("MULTIFACE_REPOST_CHECK_IN_BROWSER"))
        }
        Ok(r) => match r.json::<Value>().await {
          Ok(v) => match v.pointer("/data/user") {
            Some(u) if !u.is_null() => {
              out.found = true;
              out.full_name = u
                .get("full_name")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string();
              out.posts = u
                .pointer("/edge_owner_to_timeline_media/count")
                .and_then(|x| x.as_u64())
                .unwrap_or(0);
              out.is_private = u
                .get("is_private")
                .and_then(|x| x.as_bool())
                .unwrap_or(false);
              out.followed = u
                .get("followed_by_viewer")
                .and_then(|x| x.as_bool())
                .unwrap_or(false);
            }
            // Instagram answers "no user" to callers it doesn't trust, so
            // this is not proof the account is missing.
            _ => out.error = Some(err("MULTIFACE_REPOST_CHECK_IN_BROWSER")),
          },
          Err(_) => out.error = Some(err("MULTIFACE_REPOST_CHECK_IN_BROWSER")),
        },
        Err(_) => out.error = Some(err("MULTIFACE_REPOST_CHECK_IN_BROWSER")),
      }
    }
    Source::Tiktok => match fetch_tiktok(&http, &profile, &user).await {
      Ok(items) => {
        out.found = true;
        out.posts = items.len() as u64;
      }
      Err(_) => out.error = Some(err("MULTIFACE_REPOST_CHECK_IN_BROWSER")),
    },
  }
  out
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

/// What the profile's extension should do now in the open browser.
pub fn browser_job(profile_id: &str) -> Value {
  read_db(|db| {
    let Some(s) = db.profiles.get(profile_id).filter(|s| s.enabled) else {
      return serde_json::json!({});
    };
    let st = db.state.get(profile_id);
    let fetch = st.map(|x| x.want_browser_fetch).unwrap_or(true)
      || st.map(|x| x.items.is_empty()).unwrap_or(true);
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

fn num(v: &Value, keys: &[&str]) -> u64 {
  keys
    .iter()
    .find_map(|k| v.get(*k).and_then(|x| x.as_u64()))
    .unwrap_or(0)
}

/// Public posts of `username`, read with the profile's own Instagram session.
async fn fetch_instagram(
  http: &reqwest::Client,
  profile: &BrowserProfile,
  username: &str,
  pages: usize,
) -> Result<Vec<Fetched>, String> {
  let cookies = cookie_header(profile, "instagram.com")?;
  let csrf = cookies
    .split("; ")
    .find_map(|c| c.strip_prefix("csrftoken="))
    .unwrap_or("")
    .to_string();
  let user = username.trim().trim_start_matches('@');
  let get = |url: String| {
    http
      .get(url)
      .header("cookie", &cookies)
      .header("x-ig-app-id", IG_APP_ID)
      .header("x-csrftoken", &csrf)
      .header("x-requested-with", "XMLHttpRequest")
      .header("referer", format!("https://www.instagram.com/{user}/"))
      .send()
  };
  let info: Value = get(format!(
    "https://www.instagram.com/api/v1/users/web_profile_info/?username={user}"
  ))
  .await
  .map_err(|e| e.to_string())?
  .json()
  .await
  .map_err(|_| err("MULTIFACE_REPOST_FETCH_BLOCKED"))?;
  let uid = info
    .pointer("/data/user/id")
    .and_then(|v| v.as_str())
    .ok_or_else(|| err("MULTIFACE_REPOST_ACCOUNT_NOT_FOUND"))?
    .to_string();
  let mut out = Vec::new();
  let mut max_id = String::new();
  for page in 0..pages {
    if page > 0 {
      tokio::time::sleep(Duration::from_millis(2500 + (page as u64 * 700) % 2000)).await;
    }
    let mut url = format!("https://www.instagram.com/api/v1/feed/user/{uid}/?count=33");
    if !max_id.is_empty() {
      url.push_str(&format!("&max_id={max_id}"));
    }
    let resp = get(url).await.map_err(|e| e.to_string())?;
    if resp.status().as_u16() == 429 || resp.status().as_u16() == 401 {
      break; // Instagram wants a break; keep what we have.
    }
    let v: Value = resp
      .json()
      .await
      .map_err(|_| err("MULTIFACE_REPOST_FETCH_BLOCKED"))?;
    for it in v
      .get("items")
      .and_then(|i| i.as_array())
      .into_iter()
      .flatten()
    {
      if it.get("media_type").and_then(|m| m.as_u64()) != Some(2) {
        continue;
      }
      let Some(video) = it.pointer("/video_versions/0/url").and_then(|u| u.as_str()) else {
        continue;
      };
      let id = it
        .get("pk")
        .map(|p| p.to_string().trim_matches('"').to_string())
        .unwrap_or_default();
      out.push(Fetched {
        item: Item {
          id: format!("ig_{id}"),
          posted_at: num(it, &["taken_at"]),
          views: num(it, &["play_count", "ig_play_count", "view_count"]),
          likes: num(it, &["like_count"]),
          comments: num(it, &["comment_count"]),
          shares: 0,
          duration_s: it
            .get("video_duration")
            .and_then(|d| d.as_f64())
            .unwrap_or(0.0),
          caption: it
            .pointer("/caption/text")
            .and_then(|c| c.as_str())
            .unwrap_or("")
            .to_string(),
        },
        video_url: video.to_string(),
        thumb: it
          .pointer("/image_versions2/candidates/0/url")
          .and_then(|u| u.as_str())
          .unwrap_or("")
          .to_string(),
      });
    }
    match v.get("next_max_id").and_then(|m| m.as_str()) {
      Some(m) if v.get("more_available").and_then(|b| b.as_bool()) == Some(true) => {
        max_id = m.to_string()
      }
      _ => break,
    }
  }
  if out.is_empty() {
    return Err(err("MULTIFACE_REPOST_NOTHING_FOUND"));
  }
  Ok(out)
}

/// Public videos of a TikTok account, from the data TikTok puts into its own
/// profile page for the signed-in session. TikTok only puts the newest posts
/// there, so this source sees fewer videos than Instagram.
async fn fetch_tiktok(
  http: &reqwest::Client,
  profile: &BrowserProfile,
  username: &str,
) -> Result<Vec<Fetched>, String> {
  let cookies = cookie_header(profile, "tiktok.com")?;
  let user = username.trim().trim_start_matches('@');
  let html = http
    .get(format!("https://www.tiktok.com/@{user}"))
    .header("cookie", &cookies)
    .send()
    .await
    .map_err(|e| e.to_string())?
    .text()
    .await
    .map_err(|e| e.to_string())?;
  let marker = "id=\"__UNIVERSAL_DATA_FOR_REHYDRATION__\" type=\"application/json\">";
  let start = html
    .find(marker)
    .ok_or_else(|| err("MULTIFACE_REPOST_FETCH_BLOCKED"))?
    + marker.len();
  let end = html[start..]
    .find("</script>")
    .ok_or_else(|| err("MULTIFACE_REPOST_FETCH_BLOCKED"))?;
  let data: Value = serde_json::from_str(&html[start..start + end])
    .map_err(|_| err("MULTIFACE_REPOST_FETCH_BLOCKED"))?;
  let mut out = Vec::new();
  let mut stack = vec![&data];
  // The item list sits at different paths across TikTok versions: walk it.
  while let Some(v) = stack.pop() {
    match v {
      Value::Object(m) => {
        if m.contains_key("video") && m.contains_key("stats") && m.contains_key("createTime") {
          let id = m
            .get("id")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string();
          let play = v
            .pointer("/video/playAddr")
            .and_then(|x| x.as_str())
            .unwrap_or("");
          if !id.is_empty() && !play.is_empty() {
            let stats = &m["stats"];
            out.push(Fetched {
              item: Item {
                id: format!("tt_{id}"),
                posted_at: m
                  .get("createTime")
                  .and_then(|x| x.as_str().and_then(|s| s.parse().ok()).or(x.as_u64()))
                  .unwrap_or(0),
                views: num(stats, &["playCount"]),
                likes: num(stats, &["diggCount"]),
                comments: num(stats, &["commentCount"]),
                shares: num(stats, &["shareCount"]),
                duration_s: v
                  .pointer("/video/duration")
                  .and_then(|x| x.as_f64())
                  .unwrap_or(0.0),
                caption: m
                  .get("desc")
                  .and_then(|x| x.as_str())
                  .unwrap_or("")
                  .to_string(),
              },
              video_url: play.to_string(),
              thumb: v
                .pointer("/video/cover")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string(),
            });
          }
        }
        stack.extend(m.values());
      }
      Value::Array(a) => stack.extend(a.iter()),
      _ => {}
    }
  }
  if out.is_empty() {
    return Err(err("MULTIFACE_REPOST_NOTHING_FOUND"));
  }
  Ok(out)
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
