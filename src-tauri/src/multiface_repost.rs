//! MultiFace Repost: one click on a video of the office's own Instagram or
//! TikTok account sends it to YouTube, Facebook or both.
//!
//! The person opens the office's profile on the site and clicks the
//! button on a video. The profile's MultiFace extension hands over that one
//! video; this module cleans every trace of where it came from, writes the
//! title and description with Groq, and keeps the record of what went where.
//! It never lists or reads an account by itself, and publishing stays with
//! the person.

use multiface_core::repost::{self, Destination, Source};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Duration;

const MAGIC: &[u8; 6] = b"MFGRQ1";
/// Videos kept in a profile's list, and lines kept in the record.
const QUEUE_MAX: usize = 60;
const RECORD_MAX: usize = 5000;

fn err(code: &str) -> String {
  serde_json::json!({ "code": code }).to_string()
}

fn now() -> u64 {
  std::time::SystemTime::now()
    .duration_since(std::time::UNIX_EPOCH)
    .map(|d| d.as_secs())
    .unwrap_or(0)
}

// ------------------------------------------------------------------ store

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct RepostSettings {
  pub facebook: bool,
  /// One line about the channel, for Groq ("Tech tutorials, friendly").
  pub style: String,
  /// Empty = the caption's own language.
  pub language: String,
}

impl Default for RepostSettings {
  fn default() -> Self {
    RepostSettings {
      facebook: true,
      style: String::new(),
      language: String::new(),
    }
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
  /// Root folder for videos; `<root>\MultiFace Videos\<site>_<user>`.
  pub root: String,
  pub groq_keys: Vec<GroqKey>,
  pub groq_model: String,
  /// The office's own accounts, confirmed by the person. Only their videos
  /// can be sent.
  pub accounts: Vec<String>,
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
#[serde(default)]
pub struct QueueItem {
  pub id: String,
  pub source: Source,
  /// The code in the video's link (`/reel/<code>/`, `/video/<code>`).
  pub code: String,
  /// The office account it came from.
  pub user: String,
  pub caption: String,
  #[serde(skip_serializing)]
  pub video_url: String,
  pub duration_s: f64,
  pub picked_at: u64,
  pub stage: Stage,
  pub progress: f32,
  pub error: Option<String>,
  pub file: Option<String>,
  pub titles: Vec<String>,
  pub title: String,
  pub youtube_description: String,
  pub facebook_title: String,
  pub facebook_description: String,
  /// Whether Groq wrote the text (else it is the cleaned caption).
  pub ai_text: bool,
  /// Put into an upload page.
  pub uploaded: Vec<Destination>,
  /// Published, as seen on the site or confirmed by the person.
  pub published: Vec<Destination>,
  pub checker_ok: bool,
  /// Local copy of the preview picture.
  pub thumb_file: Option<String>,
}

/// One published video.
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(default)]
pub struct RecordLine {
  pub item: String,
  pub code: String,
  pub user: String,
  pub title: String,
  pub destination: String,
  pub profile_id: String,
  pub profile_name: String,
  /// The published video's link, when the site showed it.
  pub url: String,
  /// Unix seconds.
  pub at: u64,
}

/// Whether a site was signed in when the profile last opened it.
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct Login {
  pub signed_in: bool,
  pub at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct ProfileState {
  pub queue: Vec<QueueItem>,
  pub logins: BTreeMap<String, Login>,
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
  record: Vec<RecordLine>,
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

#[derive(Debug, Serialize)]
pub struct RepostView {
  settings: RepostSettings,
  pub queue: Vec<QueueItem>,
  accounts: Vec<String>,
  logins: BTreeMap<String, Login>,
  has_groq_key: bool,
}

/// Where videos go when no folder was chosen: the user's Videos folder.
fn default_root() -> String {
  dirs::video_dir()
    .or_else(dirs::home_dir)
    .map(|p| p.to_string_lossy().into_owned())
    .unwrap_or_default()
}

fn root_of(global: &Global) -> String {
  let chosen = global.root.trim();
  // A folder restored from another PC may not exist on this one.
  if chosen.is_empty() || !Path::new(chosen).is_dir() {
    default_root()
  } else {
    chosen.to_string()
  }
}

fn folder_for(global: &Global, source: Source, user: &str) -> PathBuf {
  PathBuf::from(root_of(global))
    .join("MultiFace Videos")
    .join(repost::folder_name(source, user))
}

#[tauri::command]
pub fn multiface_repost_get(profile_id: String) -> RepostView {
  read_db(|db| {
    let st = db.state.get(&profile_id).cloned().unwrap_or_default();
    RepostView {
      settings: db.profiles.get(&profile_id).cloned().unwrap_or_default(),
      queue: st.queue,
      accounts: db.global.accounts.clone(),
      logins: st.logins,
      has_groq_key: !db.global.groq_keys.is_empty(),
    }
  })
}

#[tauri::command]
pub fn multiface_repost_set(profile_id: String, settings: RepostSettings) -> RepostView {
  with_db(|db| {
    db.profiles.insert(profile_id.clone(), settings);
  });
  multiface_repost_get(profile_id)
}

#[derive(Serialize)]
pub struct GlobalView {
  root: String,
  groq_keys: Vec<GroqKey>,
  groq_model: String,
  accounts: Vec<String>,
}

#[tauri::command]
pub fn multiface_repost_global_get() -> GlobalView {
  read_db(|db| GlobalView {
    root: root_of(&db.global),
    groq_keys: db.global.groq_keys.clone(),
    groq_model: db.global.groq_model.clone(),
    accounts: db.global.accounts.clone(),
  })
}

#[tauri::command]
pub fn multiface_repost_global_set(root: String, groq_model: String) -> GlobalView {
  with_db(|db| {
    db.global.root = root.trim().to_string();
    db.global.groq_model = groq_model.trim().to_string();
  });
  multiface_repost_global_get()
}

/// Adds an account the person confirmed to be their office's own.
#[tauri::command]
pub fn multiface_repost_account_add(username: String) -> GlobalView {
  let user = repost::account_from_text(&username);
  if !user.is_empty() {
    with_db(|db| {
      if !db.global.accounts.contains(&user) {
        db.global.accounts.push(user);
      }
    });
  }
  multiface_repost_global_get()
}

#[tauri::command]
pub fn multiface_repost_account_remove(username: String) -> GlobalView {
  with_db(|db| db.global.accounts.retain(|a| *a != username));
  multiface_repost_global_get()
}

/// Everything published, newest first.
#[tauri::command]
pub fn multiface_repost_record() -> Vec<RecordLine> {
  read_db(|db| db.record.iter().rev().cloned().collect())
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

/// A video was put into an upload page (or taken back).
pub fn mark(profile_id: &str, item_id: &str, destination: Destination, on: bool) -> RepostView {
  update_item(profile_id, item_id, |q| {
    q.uploaded.retain(|d| *d != destination);
    if on {
      q.uploaded.push(destination);
    }
  });
  multiface_repost_get(profile_id.to_string())
}

fn destination_name(d: Destination) -> &'static str {
  match d {
    Destination::Youtube => "youtube",
    Destination::Facebook => "facebook",
  }
}

/// The site showed the video as published, or the person said so: one line
/// in the record.
pub fn published(profile_id: &str, item_id: &str, destination: Destination, url: &str) {
  let profile_name = crate::profile::ProfileManager::instance()
    .find_profile(profile_id)
    .map(|p| p.name)
    .unwrap_or_default();
  with_db(|db| {
    let Some(q) = db
      .state
      .get_mut(profile_id)
      .and_then(|s| s.queue.iter_mut().find(|q| q.id == item_id))
    else {
      return;
    };
    if !q.uploaded.contains(&destination) {
      q.uploaded.push(destination);
    }
    if !q.published.contains(&destination) {
      q.published.push(destination);
    }
    let line = RecordLine {
      item: q.id.clone(),
      code: q.code.clone(),
      user: q.user.clone(),
      title: q.title.clone(),
      destination: destination_name(destination).to_string(),
      profile_id: profile_id.to_string(),
      profile_name,
      url: url.to_string(),
      at: now(),
    };
    record_line(&mut db.record, line);
  });
}

/// The same video on the same site from the same profile is one line; a
/// link that arrives later completes it.
fn record_line(record: &mut Vec<RecordLine>, line: RecordLine) {
  if let Some(old) = record.iter_mut().find(|r| {
    r.item == line.item && r.destination == line.destination && r.profile_id == line.profile_id
  }) {
    if old.url.is_empty() {
      old.url = line.url;
    }
    return;
  }
  record.push(line);
  if record.len() > RECORD_MAX {
    let extra = record.len() - RECORD_MAX;
    record.drain(..extra);
  }
}

/// Takes a video off the list and deletes its file.
#[tauri::command]
pub fn multiface_repost_remove(profile_id: String, item_id: String) -> RepostView {
  let gone = with_db(|db| {
    let st = db.state.get_mut(&profile_id)?;
    let i = st.queue.iter().position(|q| q.id == item_id)?;
    Some(st.queue.remove(i))
  });
  if let Some(q) = gone {
    for f in [q.file, q.thumb_file].into_iter().flatten() {
      let _ = std::fs::remove_file(f);
    }
  }
  multiface_repost_get(profile_id)
}

/// The extension saw a site open: signed in or not.
pub fn login_seen(profile_id: &str, site: &str, signed_in: bool) {
  if !["instagram", "tiktok", "youtube", "facebook"].contains(&site) {
    return;
  }
  with_db(|db| {
    db.state
      .entry(profile_id.to_string())
      .or_default()
      .logins
      .insert(
        site.to_string(),
        Login {
          signed_in,
          at: now(),
        },
      );
  });
}

/// Picks a title from the three Groq options: it becomes the file name, which
/// YouTube uses as the title.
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

// ------------------------------------------------------- the clicked video

/// The video the person clicked, as the page gave it.
#[derive(Debug, Clone, Deserialize)]
pub struct Picked {
  id: String,
  #[serde(default)]
  source: Source,
  code: String,
  user: String,
  #[serde(default)]
  caption: String,
  #[serde(default)]
  duration_s: f64,
  video_url: String,
}

fn plain_id(id: &str) -> bool {
  !id.is_empty()
    && id.len() <= 64
    && id
      .chars()
      .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

fn is_video_address(source: Source, url: &str) -> bool {
  url::Url::parse(url).is_ok_and(|u| {
    u.scheme() == "https"
      && u
        .host_str()
        .is_some_and(|h| repost::is_source_file(source, h))
  })
}

/// Puts the clicked video on the profile's list. `Ok(true)`: the browser
/// should download it now; `Ok(false)`: it is here already.
pub fn pick(profile_id: &str, p: Picked) -> Result<bool, String> {
  let user = repost::normalize_username(&p.user);
  if !plain_id(&p.id) || !plain_id(&p.code) || user.is_empty() {
    return Err(err("MULTIFACE_REPOST_NO_VIDEO"));
  }
  let account = repost::account_key(p.source, &user);
  if !read_db(|db| db.global.accounts.contains(&account)) {
    return Err(err("MULTIFACE_REPOST_ACCOUNT_NEW"));
  }
  if !is_video_address(p.source, &p.video_url) {
    return Err(err("MULTIFACE_REPOST_NO_VIDEO"));
  }
  let (download, write_text) = with_db(|db| {
    let st = db.state.entry(profile_id.to_string()).or_default();
    if let Some(q) = st.queue.iter_mut().find(|q| q.id == p.id) {
      let here = q.stage == Stage::Ready
        && q.checker_ok
        && q.file.as_deref().is_some_and(|f| Path::new(f).is_file());
      let working = q.stage == Stage::Cleaning;
      q.video_url = p.video_url.clone();
      if !here && !working {
        q.stage = Stage::Waiting;
        q.progress = 0.0;
        q.error = None;
        q.file = None;
      }
      return (!here && !working, !q.ai_text);
    }
    let title = repost::title_from_caption(&p.caption, 100);
    let text = repost::clean_caption(&p.caption);
    st.queue.push(QueueItem {
      id: p.id.clone(),
      source: p.source,
      code: p.code.clone(),
      user: user.clone(),
      caption: p.caption.clone(),
      video_url: p.video_url.clone(),
      duration_s: p.duration_s,
      picked_at: now(),
      titles: vec![title.clone()]
        .into_iter()
        .filter(|t| !t.is_empty())
        .collect(),
      title: title.clone(),
      youtube_description: text.clone(),
      facebook_title: title,
      facebook_description: text,
      ..Default::default()
    });
    // The oldest videos that already went out leave the list first.
    while st.queue.len() > QUEUE_MAX {
      let i = st
        .queue
        .iter()
        .position(|q| !q.uploaded.is_empty())
        .unwrap_or(0);
      st.queue.remove(i);
    }
    (true, true)
  });
  log::info!(
    "Repost picked profile={profile_id} item={} download={download}",
    p.id
  );
  if write_text {
    let (pid, iid, caption) = (profile_id.to_string(), p.id.clone(), p.caption.clone());
    tauri::async_runtime::spawn(async move {
      write_captions(&pid, &iid, &caption).await;
    });
  }
  Ok(download)
}

/// Titles, description and hashtags from Groq, while the video downloads.
async fn write_captions(profile_id: &str, item_id: &str, caption: &str) {
  let settings = read_db(|db| db.profiles.get(profile_id).cloned().unwrap_or_default());
  let Some(c) = groq_captions(caption, &settings).await else {
    return;
  };
  update_item(profile_id, item_id, |x| {
    // A title the person already chose stays.
    if x.title.is_empty() || x.titles.first() == Some(&x.title) {
      x.title = c.titles.first().cloned().unwrap_or_else(|| x.title.clone());
    }
    x.titles = c.titles.clone();
    x.youtube_description = c.youtube_description.clone();
    x.facebook_title = c.facebook_title.clone();
    x.facebook_description = c.facebook_description.clone();
    x.ai_text = true;
  });
}

/// New titles and description for a video, on request.
pub async fn rewrite(profile_id: &str, item_id: &str) {
  let caption = read_db(|db| {
    db.state
      .get(profile_id)
      .and_then(|s| s.queue.iter().find(|q| q.id == item_id))
      .map(|q| q.caption.clone())
  });
  if let Some(caption) = caption {
    write_captions(profile_id, item_id, &caption).await;
  }
}

/// How far the browser's download got.
pub fn download_progress(profile_id: &str, item_id: &str, fraction: f32) {
  update_item(profile_id, item_id, |x| {
    if matches!(x.stage, Stage::Waiting | Stage::Downloading) {
      x.stage = Stage::Downloading;
      x.progress = fraction.clamp(0.0, 1.0);
    }
  });
}

/// The browser could not download it.
pub fn download_failed(profile_id: &str, item_id: &str, reason: &str) {
  log::warn!(
    "Repost download failed profile={profile_id} item={item_id} reason=\"{}\"",
    reason.chars().take(120).collect::<String>()
  );
  update_item(profile_id, item_id, |x| {
    x.stage = Stage::Failed;
    x.error = Some(err("MULTIFACE_REPOST_DOWNLOAD_FAILED"));
  });
}

fn tmp_dir() -> PathBuf {
  crate::app_dirs::cache_dir().join("multiface-repost")
}

/// Whether the profile is waiting for this item's file.
pub fn expects(profile_id: &str, item_id: &str) -> bool {
  read_db(|db| {
    db.state.get(profile_id).is_some_and(|s| {
      s.queue
        .iter()
        .any(|q| q.id == item_id && matches!(q.stage, Stage::Waiting | Stage::Downloading))
    })
  })
}

/// Where a browser-downloaded video is written before cleaning.
pub fn raw_path(profile_id: &str, item_id: &str) -> PathBuf {
  tmp_dir().join(format!(
    "{}.download",
    sha_hex(&format!("{profile_id}/{item_id}"))
  ))
}

/// Where a preview picture is kept.
pub fn save_thumb(profile_id: &str, item_id: &str, jpeg: &[u8]) {
  // JPEG or WebP, as the sites send them.
  if !(jpeg.starts_with(&[0xff, 0xd8]) || jpeg.starts_with(b"RIFF")) {
    return;
  }
  let _ = std::fs::create_dir_all(tmp_dir());
  let t = tmp_dir().join(format!("{}.jpg", sha_hex(item_id)));
  if std::fs::write(&t, jpeg).is_ok() {
    update_item(profile_id, item_id, |x| {
      x.thumb_file = Some(t.to_string_lossy().into_owned())
    });
  }
}

/// A video the browser downloaded: clean, check, and make it ready.
pub fn video_received(profile_id: &str, item_id: &str) {
  let pid = profile_id.to_string();
  let iid = item_id.to_string();
  update_item(&pid, &iid, |x| {
    x.stage = Stage::Cleaning;
    x.progress = 1.0;
  });
  tauri::async_runtime::spawn(async move {
    let raw = raw_path(&pid, &iid);
    let r = match read_db(|db| {
      db.state
        .get(&pid)
        .and_then(|s| s.queue.iter().find(|q| q.id == iid).cloned())
        .map(|q| (folder_for(&db.global, q.source, &q.user), q))
    }) {
      Some((folder, q)) => {
        // Give Groq a moment, so the file is named after the good title.
        if !q.ai_text && read_db(|db| !db.global.groq_keys.is_empty()) {
          for _ in 0..40 {
            let done = read_db(|db| {
              db.state
                .get(&pid)
                .and_then(|s| s.queue.iter().find(|q| q.id == iid))
                .is_none_or(|q| q.ai_text)
            });
            if done {
              break;
            }
            tokio::time::sleep(Duration::from_millis(250)).await;
          }
        }
        match std::fs::create_dir_all(&folder) {
          Ok(()) => finish(&pid, &folder, &q, &raw).await,
          Err(e) => Err(e.to_string()),
        }
      }
      None => Ok(()),
    };
    if let Err(e) = r {
      log::warn!("Repost cleaning failed profile={pid} item={iid} err=\"{e}\"");
      update_item(&pid, &iid, |x| {
        x.stage = Stage::Failed;
        x.error = Some(e.clone());
      });
    }
    let _ = std::fs::remove_file(&raw);
  });
}

/// Once at app start: a download or cleaning cut off by a restart shows as
/// failed (one click tries again), and what older versions kept is removed.
pub fn start() {
  with_db(|db| {
    for st in db.state.values_mut() {
      for q in &mut st.queue {
        if !matches!(q.stage, Stage::Ready | Stage::Failed) {
          q.stage = Stage::Failed;
          q.error = Some(err("MULTIFACE_REPOST_INTERRUPTED"));
        }
      }
    }
  });
  // Sign-in cookies the old auto-fetch kept.
  let _ = std::fs::remove_dir_all(
    crate::app_dirs::data_dir()
      .join("multiface-drive")
      .join("cookies"),
  );
}

// ---------------------------------------------------------- backup

/// What of Repost travels in the Google backup: settings, the office
/// accounts, Groq keys and the record. Videos and tokens never do.
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct Portable {
  global: Global,
  profiles: BTreeMap<String, RepostSettings>,
  groq_keys: Vec<String>,
  record: Vec<RecordLine>,
}

/// Always in the same order for the same contents, so two PCs with the same
/// settings agree that nothing changed.
pub fn export() -> Portable {
  let keys = load_keys();
  read_db(|db| {
    let mut pairs: Vec<(String, String)> = keys
      .into_iter()
      .enumerate()
      .map(|(i, k)| {
        let label = db
          .global
          .groq_keys
          .get(i)
          .map(|g| g.label.clone())
          .unwrap_or_default();
        (k, label)
      })
      .collect();
    pairs.sort();
    let mut accounts = db.global.accounts.clone();
    accounts.sort();
    let mut record = db.record.clone();
    record.sort_by(|a, b| (a.at, &a.item, &a.destination).cmp(&(b.at, &b.item, &b.destination)));
    Portable {
      global: Global {
        root: db.global.root.clone(),
        groq_model: db.global.groq_model.clone(),
        groq_keys: pairs
          .iter()
          .map(|(_, label)| GroqKey {
            label: label.clone(),
            ..Default::default()
          })
          .collect(),
        accounts,
      },
      profiles: db
        .profiles
        .iter()
        .map(|(k, v)| (k.clone(), v.clone()))
        .collect(),
      groq_keys: pairs.into_iter().map(|(k, _)| k).collect(),
      record,
    }
  })
}

/// Takes in a backup: as it is when nothing changed here since the last one,
/// else merged (`merge`), so nothing on this PC is lost.
pub fn import(p: Portable, merge: bool) {
  let mut keys = p.groq_keys.clone();
  let mut labels = p.global.groq_keys.clone();
  labels.resize(keys.len(), GroqKey::default());
  if merge {
    let mine = read_db(|db| db.global.groq_keys.clone());
    for (i, k) in load_keys().into_iter().enumerate() {
      if !keys.contains(&k) {
        keys.push(k);
        labels.push(mine.get(i).cloned().unwrap_or_default());
      }
    }
  }
  if let Err(e) = store_keys(&keys) {
    log::warn!("Backup: Groq keys not stored err=\"{e}\"");
    return;
  }
  with_db(|db| {
    let mut accounts = p.global.accounts.clone();
    let mut record = p.record.clone();
    let mut profiles: HashMap<String, RepostSettings> = p.profiles.into_iter().collect();
    if merge {
      for a in std::mem::take(&mut db.global.accounts) {
        if !accounts.contains(&a) {
          accounts.push(a);
        }
      }
      for r in std::mem::take(&mut db.record) {
        record_line(&mut record, r);
      }
      record.sort_by_key(|r| r.at);
      for (id, s) in std::mem::take(&mut db.profiles) {
        profiles.entry(id).or_insert(s);
      }
    }
    db.global = Global {
      root: p.global.root,
      groq_model: p.global.groq_model,
      groq_keys: labels,
      accounts,
    };
    db.profiles = profiles;
    db.record = record;
  });
}

// ---------------------------------------------------------- clean the file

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

/// Cleans a downloaded video, checks it, and puts it in the folder as ready.
async fn finish(profile_id: &str, folder: &Path, q: &QueueItem, raw: &Path) -> Result<(), String> {
  let tmp_dir = tmp_dir();
  let title = read_db(|db| {
    db.state
      .get(profile_id)
      .and_then(|s| s.queue.iter().find(|x| x.id == q.id))
      .map(|x| x.title.clone())
      .unwrap_or_default()
  });
  // Clean, then check: a file the checker fails never reaches the folder.
  let ffmpeg = ensure_ffmpeg().await?;
  let ffprobe = ffmpeg_path("ffprobe");
  let stem = unique_stem(folder, &repost::file_stem(&title, &q.id), Path::new(""));
  let out = folder.join(format!("{stem}.mp4"));
  // MP4 keeps whole seconds; anything finer would never match in the check.
  let creation = chrono::Utc::now()
    .format("%Y-%m-%dT%H:%M:%S.000000Z")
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

fn exe_name(name: &str) -> String {
  if cfg!(windows) {
    format!("{name}.exe")
  } else {
    name.to_string()
  }
}

/// The copy the installer brings, next to the app; else one downloaded
/// earlier (or about to be).
fn ffmpeg_path(name: &str) -> PathBuf {
  let bundled = std::env::current_exe()
    .ok()
    .and_then(|e| e.parent().map(|d| d.join("ffmpeg").join(exe_name(name))));
  if let Some(b) = bundled.filter(|b| b.is_file()) {
    return b;
  }
  if !cfg!(windows) {
    // Other systems use the one on PATH.
    return PathBuf::from(name);
  }
  crate::app_dirs::data_dir()
    .join("multiface-tools")
    .join(exe_name(name))
}

/// Normally the installer's copy. Without it: ffmpeg from gyan.dev (the build
/// ffmpeg.org links for Windows), checked against its published SHA-256. Other systems use the one on PATH.
async fn ensure_ffmpeg() -> Result<PathBuf, String> {
  let ffmpeg = ffmpeg_path("ffmpeg");
  if !cfg!(windows) || (ffmpeg.exists() && ffmpeg_path("ffprobe").exists()) {
    return Ok(ffmpeg);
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

/// Groq's address; the click check points a development build at its own copy.
fn groq_base() -> String {
  #[cfg(debug_assertions)]
  if let Ok(base) = std::env::var("MF_CHECK_GROQ") {
    return base;
  }
  "https://api.groq.com/openai/v1".into()
}

async fn groq_models(key: &str) -> Result<Vec<String>, String> {
  let resp = reqwest::Client::new()
    .get(format!("{}/models", groq_base()))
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
     Rules: no Instagram/TikTok wording (no 'link in bio', no @mentions, no #fyp). Titles under 90 characters, clear, searchable, no clickbait lies, no emojis spam (max 1). No hashtags inside titles or descriptions; put 5 to 8 relevant, searchable ones in \"hashtags\". Never invent facts, names, dates or links that are not in the caption.\n\
     Answer only JSON: {{\"titles\":[3 different YouTube titles],\"youtube_description\":\"...\",\"facebook_title\":\"...\",\"facebook_description\":\"...\",\"hashtags\":[\"#...\"]}}\n\n\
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
      .post(format!("{}/chat/completions", groq_base()))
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
    let mut tags: Vec<String> = j
      .get("hashtags")
      .and_then(|t| t.as_array())
      .into_iter()
      .flatten()
      .filter_map(|t| t.as_str())
      .map(str::to_string)
      .collect();
    if tags.is_empty() {
      tags = repost::hashtags(caption);
    }
    return Some(Captions {
      facebook_title: Some(s("facebook_title"))
        .filter(|x| !x.is_empty())
        .unwrap_or_else(|| titles[0].clone()),
      youtube_description: Some(s("youtube_description"))
        .filter(|x| !x.is_empty())
        .map(|d| repost::with_hashtags(&d, &tags, 8))
        .unwrap_or_else(|| clean.clone()),
      facebook_description: Some(s("facebook_description"))
        .filter(|x| !x.is_empty())
        .map(|d| repost::with_hashtags(&d, &tags, 8))
        .unwrap_or_else(|| clean.clone()),
      titles,
    });
  }
  None
}

#[cfg(test)]
mod tests {
  use super::*;

  // The exact shape the extension sends (from a run in Chrome).
  #[test]
  fn picked_parses_and_checks_its_address() {
    let p: Picked = serde_json::from_str(
      r##"{"id":"ig_300000000000000001","code":"DAbc_1-x","user":"scholarshippost","caption":"New #ai","duration_s":12.5,"video_url":"https://scontent.cdninstagram.com/v/x.mp4","thumb":""}"##,
    )
    .unwrap();
    assert!(plain_id(&p.id) && plain_id(&p.code));
    assert!(is_video_address(Source::Instagram, &p.video_url));
    assert!(is_video_address(
      Source::Instagram,
      "https://instagram.fkhi1-1.fna.fbcdn.net/v/a.mp4"
    ));
    assert!(!is_video_address(
      Source::Instagram,
      "https://evil.com/cdninstagram.com/v.mp4"
    ));
    assert!(!is_video_address(
      Source::Instagram,
      "http://scontent.cdninstagram.com/v.mp4"
    ));
    assert!(!plain_id("../x"));
  }

  #[test]
  fn record_keeps_one_line_and_takes_a_late_link() {
    let line = |url: &str| RecordLine {
      item: "ig_1".into(),
      destination: "youtube".into(),
      profile_id: "p".into(),
      url: url.into(),
      ..Default::default()
    };
    let mut r = Vec::new();
    record_line(&mut r, line(""));
    record_line(&mut r, line("https://youtu.be/abc"));
    record_line(&mut r, line("https://youtu.be/other"));
    assert_eq!(r.len(), 1);
    assert_eq!(r[0].url, "https://youtu.be/abc");
  }

  // A file written by 2.0.8 still opens: the token must survive.
  #[test]
  fn old_database_still_opens() {
    let old = r#"{"global":{"root":"","groq_keys":[{"label":"Key 1","resting_until":0,"last_error":null}],"groq_model":"","shortcut":""},
      "profiles":{"p":{"enabled":true,"source":"instagram","username":"recode_mind_","youtube":true,"facebook":true,"rule":{"per_day":3},"style":"x","language":""}},
      "state":{"p":{"check_user":"","account":null,"items":{},"queue":[{"id":"ig_1","caption":"c","thumb":"","video_url":"u","views":1,"likes":1,"posted_at":1,"duration_s":1.0,"picked_day":"d","stage":"ready","progress":1.0,"error":null,"file":null,"titles":[],"title":"t","youtube_description":"","facebook_title":"","facebook_description":"","hashtags":[],"uploaded":["youtube"],"checker_ok":true}],"done":[],"token":"0123456789012345678901234567890123456789"}}}"#;
    let db: Db = serde_json::from_str(old).unwrap();
    assert_eq!(db.state["p"].token.len(), 40);
    assert_eq!(db.state["p"].queue[0].uploaded, vec![Destination::Youtube]);
    assert_eq!(db.profiles["p"].style, "x");
    assert_eq!(db.global.groq_keys.len(), 1);
  }
}
