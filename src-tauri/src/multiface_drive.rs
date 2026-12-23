//! MultiFace Google Drive sync.
//!
//! Every profile (cookies, logins, bookmarks, history, proxies, groups,
//! extensions, settings) syncs between PCs through Donut's own sync engine,
//! with Donut's free self-hosted mode. The "self-hosted server" is the
//! `donut-sync` library running inside this app on 127.0.0.1, and its storage
//! is `rclone serve s3`, which keeps the objects encrypted with the user's
//! backup password in the app-only folder of their Google Drive.
//!
//! The pure parts (URLs, rclone config, redirect parsing) are in
//! `multiface_core::drive` and tested there.

use base64::Engine as _;
use multiface_core::drive;
use rand::RngExt as _;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::path::PathBuf;
use std::sync::Mutex;
use tokio::io::{AsyncReadExt, AsyncWriteExt};

const MAGIC: &[u8; 6] = b"MFDRV1";

fn dir() -> PathBuf {
  crate::app_dirs::data_dir().join("multiface-drive")
}

fn secret_path(name: &str) -> PathBuf {
  dir().join(format!("{name}.dat"))
}

fn put_secret(name: &str, value: &str) -> Result<(), String> {
  crate::vault::seal(&secret_path(name), MAGIC, value)
}

fn get_secret(name: &str) -> Option<String> {
  crate::vault::open(&secret_path(name), MAGIC).ok().flatten()
}

fn err(code: &str) -> String {
  serde_json::json!({ "code": code }).to_string()
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct DriveConfig {
  client_id: String,
  enabled: bool,
  /// The Google account signed in on this PC.
  #[serde(default)]
  email: String,
  /// Kept between runs: the sync engine knows the server by its address.
  #[serde(default)]
  s3_port: u16,
  #[serde(default)]
  sync_port: u16,
}

fn load() -> DriveConfig {
  std::fs::read_to_string(dir().join("drive.json"))
    .ok()
    .and_then(|s| serde_json::from_str(&s).ok())
    .unwrap_or_default()
}

fn save(c: &DriveConfig) -> Result<(), String> {
  std::fs::create_dir_all(dir()).map_err(|e| e.to_string())?;
  let tmp = dir().join("drive.json.tmp");
  std::fs::write(
    &tmp,
    serde_json::to_vec_pretty(c).map_err(|e| e.to_string())?,
  )
  .map_err(|e| e.to_string())?;
  std::fs::rename(tmp, dir().join("drive.json")).map_err(|e| e.to_string())
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct DriveStatus {
  client_id: String,
  email: String,
  /// The app was built with its own Google client: one-click sign-in.
  built_in_client: bool,
  has_secret: bool,
  authorized: bool,
  has_password: bool,
  enabled: bool,
  running: bool,
  rclone_installed: bool,
  last_error: Option<String>,
  /// off, starting, restoring, backing_up, pending, offline or done.
  phase: &'static str,
  /// Unix seconds of the last complete backup.
  last_backup: u64,
  /// Something on this PC has not reached Drive yet.
  pending: bool,
}

/// What is known about the backup itself, kept between runs.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
struct BackupState {
  last_ok: u64,
  /// Something here has not reached Drive yet.
  pending: bool,
  /// The settings as last written to or read from the backup.
  settings_hash: String,
  settings_at: u64,
}

static BACKUP: Mutex<Option<BackupState>> = Mutex::new(None);

fn backup_state() -> BackupState {
  let mut g = BACKUP.lock().unwrap_or_else(|p| p.into_inner());
  g.get_or_insert_with(|| {
    std::fs::read_to_string(dir().join("backup.json"))
      .ok()
      .and_then(|s| serde_json::from_str(&s).ok())
      .unwrap_or_default()
  })
  .clone()
}

fn set_backup_state(f: impl FnOnce(&mut BackupState)) {
  let mut s = backup_state();
  f(&mut s);
  if let Ok(b) = serde_json::to_vec_pretty(&s) {
    let tmp = dir().join("backup.json.tmp");
    if std::fs::write(&tmp, b).is_ok() {
      let _ = std::fs::rename(tmp, dir().join("backup.json"));
    }
  }
  *BACKUP.lock().unwrap_or_else(|p| p.into_inner()) = Some(s);
}

fn unix_now() -> u64 {
  std::time::SystemTime::now()
    .duration_since(std::time::UNIX_EPOCH)
    .map(|d| d.as_secs())
    .unwrap_or(0)
}

/// The first exchange with Drive since the app started: not begun, going on,
/// or over (done or given up).
#[derive(Clone, Copy, PartialEq)]
enum FirstPass {
  Idle,
  Going,
  Over,
}
static FIRST_PASS: Mutex<FirstPass> = Mutex::new(FirstPass::Idle);

fn first_pass() -> FirstPass {
  *FIRST_PASS.lock().unwrap_or_else(|p| p.into_inner())
}

fn set_first_pass(v: FirstPass) {
  *FIRST_PASS.lock().unwrap_or_else(|p| p.into_inner()) = v;
}

/// A profile launch waits here (at most 45 s) while the newest copies are
/// still on their way from Drive.
pub async fn wait_for_first_pass() {
  if first_pass() != FirstPass::Going {
    return;
  }
  log::info!("Launch waits for the first Drive pass");
  for _ in 0..90 {
    if first_pass() != FirstPass::Going {
      return;
    }
    tokio::time::sleep(std::time::Duration::from_millis(500)).await;
  }
}

/// The last pass could not reach Drive.
static OFFLINE: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

static RUNNING: Mutex<Option<Running>> = Mutex::new(None);
static LAST_ERROR: Mutex<Option<String>> = Mutex::new(None);

struct Running {
  rclone: std::process::Child,
  server: tauri::async_runtime::JoinHandle<()>,
  mirror: Mirror,
}

/// What the Drive mirror needs: rclone, its settings, and the two folders.
#[derive(Clone)]
struct Mirror {
  rclone: PathBuf,
  env: Vec<(String, String)>,
  store: PathBuf,
  workdir: PathBuf,
}

/// One mirror run at a time.
static MIRRORING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

impl Mirror {
  /// Whether the mirror has run here before (it keeps listings in workdir).
  fn has_state(&self) -> bool {
    std::fs::read_dir(&self.workdir)
      .map(|d| {
        d.flatten()
          .any(|e| e.file_name().to_string_lossy().ends_with(".lst"))
      })
      .unwrap_or(false)
  }

  async fn run_once(&self, resync: bool) -> Result<(i32, String), String> {
    let _ = std::fs::create_dir_all(&self.workdir);
    let mut cmd = tokio::process::Command::new(&self.rclone);
    cmd.args(drive::rclone_bisync_args(
      &self.store.to_string_lossy(),
      &self.workdir.to_string_lossy(),
      resync,
    ));
    for (k, v) in &self.env {
      cmd.env(k, v);
    }
    cmd.env("RCLONE_CONFIG", dir().join("rclone-unused.conf"));
    cmd.env("GOMEMLIMIT", "160MiB");
    cmd.stdout(std::process::Stdio::null());
    cmd.stderr(std::process::Stdio::piped());
    cmd.kill_on_drop(true);
    #[cfg(windows)]
    {
      cmd.creation_flags(0x0800_0000);
    }
    let started = std::time::Instant::now();
    let out = tokio::time::timeout(std::time::Duration::from_secs(15 * 60), cmd.output())
      .await
      .map_err(|_| "mirror took over 15 minutes".to_string())?
      .map_err(|e| e.to_string())?;
    let code = out.status.code().unwrap_or(-1);
    let tail: String = String::from_utf8_lossy(&out.stderr)
      .lines()
      .rev()
      .take(3)
      .collect::<Vec<_>>()
      .join(" | ");
    if code == 0 {
      log::info!(
        "Drive mirror done resync={resync} elapsed_ms={}",
        started.elapsed().as_millis()
      );
    } else {
      log::warn!("Drive mirror exit={code} resync={resync} tail=\"{tail}\"");
    }
    Ok((code, tail))
  }

  /// One mirror pass. A first run, or one after rclone says its listings
  /// are lost, merges both sides instead (`--resync`). A pass that only met
  /// a network fault or a file still being written is repeated as it is:
  /// merging then would bring deleted files back.
  async fn run(&self) -> bool {
    use std::sync::atomic::Ordering::SeqCst;
    if MIRRORING.swap(true, SeqCst) {
      return false;
    }
    let first = !self.has_state();
    let mut result = self.run_once(first).await;
    if let Ok((code, tail)) = &result {
      if *code != 0 && !first {
        result = if *code == 7 && !tail.contains("without --resync") {
          self.run_once(true).await
        } else {
          self.run_once(false).await
        };
      }
    }
    let ok = matches!(result, Ok((0, _)));
    if let Err(e) = &result {
      log::warn!("Drive mirror did not run err=\"{e}\"");
    }
    OFFLINE.store(!ok, SeqCst);
    MIRRORING.store(false, SeqCst);
    ok
  }

  /// A cheap picture of the folder: it changes when any file does.
  fn stamp(&self) -> String {
    fn walk(dir: &std::path::Path, h: &mut Sha256) {
      let Ok(rd) = std::fs::read_dir(dir) else {
        return;
      };
      let mut entries: Vec<_> = rd.flatten().collect();
      entries.sort_by_key(|e| e.file_name());
      for e in entries {
        let name = e.file_name();
        if name.to_string_lossy().starts_with(".rclone_temp_put_") {
          continue;
        }
        let Ok(m) = e.metadata() else { continue };
        h.update(name.as_encoded_bytes());
        if m.is_dir() {
          h.update(b"/");
          walk(&e.path(), h);
          h.update(b"..");
        } else {
          h.update(m.len().to_le_bytes());
          let at = m
            .modified()
            .ok()
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|d| d.as_nanos())
            .unwrap_or(0);
          h.update(at.to_le_bytes());
        }
      }
    }
    let mut h = Sha256::new();
    walk(&self.store, &mut h);
    hex(&h.finalize())
  }

  /// One pass, with the backup's state kept: `Some(stamp)` of what is now
  /// safe in Drive, `None` when it did not finish. A folder that changed
  /// during the pass (a new write here, or files that came in) counts as
  /// still pending, so the next pass confirms it.
  async fn back_up(&self) -> Option<String> {
    let before = self.stamp();
    if !self.run().await {
      set_backup_state(|s| s.pending = true);
      return None;
    }
    let settled = self.stamp() == before;
    set_backup_state(|s| {
      s.last_ok = unix_now();
      s.pending = !settled;
    });
    Some(before)
  }
}

fn hex(bytes: &[u8]) -> String {
  bytes.iter().map(|b| format!("{b:02x}")).collect()
}

// ------------------------------------------------------- MultiFace settings

const SETTINGS_MAGIC: &[u8; 6] = b"MFSET1";

/// MultiFace's own settings as they travel: sealed with the account's key.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
struct SettingsBackup {
  at: u64,
  hash: String,
  repost: crate::multiface_repost::Portable,
  profiles: Option<multiface_core::store::Store>,
}

fn collect_settings() -> SettingsBackup {
  let mut b = SettingsBackup {
    repost: crate::multiface_repost::export(),
    profiles: crate::multiface::export(),
    ..Default::default()
  };
  b.hash = hex(&Sha256::digest(serde_json::to_vec(&b).unwrap_or_default()));
  b
}

#[derive(Debug, PartialEq)]
enum SettingsMove {
  Nothing,
  Write,
  Take { merge: bool },
}

/// Which way the settings go. `known` is what this PC last agreed on with
/// the backup. The backup wins when it is newer; changes made here meanwhile
/// are merged into it, never dropped.
fn settings_move(mine: &str, known: &BackupState, backup: Option<(u64, &str)>) -> SettingsMove {
  let changed_here = mine != known.settings_hash;
  match backup {
    Some((_, hash)) if hash == mine => SettingsMove::Nothing,
    Some((at, _)) if at > known.settings_at => SettingsMove::Take {
      merge: changed_here,
    },
    Some(_) if !changed_here => SettingsMove::Nothing,
    _ => SettingsMove::Write,
  }
}

/// Brings MultiFace's settings and their copy in the backup together.
/// Returns whether settings came in from another PC.
fn sync_settings(
  store: &std::path::Path,
  key: &str,
  seen: &mut Option<(u64, SettingsBackup)>,
) -> bool {
  let file = store.join("multiface").join("settings.dat");
  let stamp = std::fs::metadata(&file)
    .and_then(|m| m.modified())
    .ok()
    .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
    .map(|d| d.as_nanos() as u64);
  match stamp {
    None => *seen = None,
    Some(s) if seen.as_ref().is_some_and(|(at, _)| *at == s) => {}
    Some(s) => {
      *seen = crate::vault::open_shared(&file, SETTINGS_MAGIC, key)
        .and_then(|t| serde_json::from_str(&t).ok())
        .map(|b| (s, b));
    }
  }
  let mut mine = collect_settings();
  let known = backup_state();
  let step = settings_move(
    &mine.hash,
    &known,
    seen.as_ref().map(|(_, b)| (b.at, b.hash.as_str())),
  );
  let mut came_in = false;
  if let (SettingsMove::Take { merge }, Some((_, b))) = (&step, seen.as_ref()) {
    crate::multiface_repost::import(b.repost.clone(), *merge);
    if let Some(p) = b.profiles.clone() {
      crate::multiface::import(p, *merge);
    }
    log::info!("Settings came in from the backup merged={merge}");
    came_in = true;
    let (at, hash) = (b.at, b.hash.clone());
    mine = collect_settings();
    if mine.hash == hash || !merge {
      let h = mine.hash.clone();
      set_backup_state(|s| {
        s.settings_at = at;
        s.settings_hash = h;
      });
      return true;
    }
  } else if step == SettingsMove::Nothing {
    if known.settings_hash != mine.hash {
      let at = seen.as_ref().map(|(_, b)| b.at).unwrap_or(0);
      set_backup_state(|s| {
        s.settings_at = at;
        s.settings_hash = mine.hash.clone();
      });
    }
    return false;
  }
  mine.at = unix_now().max(known.settings_at + 1);
  let Ok(text) = serde_json::to_string(&mine) else {
    return came_in;
  };
  match crate::vault::seal_shared(&file, SETTINGS_MAGIC, &text, key) {
    Ok(()) => {
      *seen = None;
      set_backup_state(|s| {
        s.settings_at = mine.at;
        s.settings_hash = mine.hash.clone();
      });
    }
    Err(e) => log::warn!("Settings not written to the backup err=\"{e}\""),
  }
  came_in
}

/// Leftovers of the old direct-to-Drive storage: rclone's unfinished upload
/// files, and profile manifests that are not readable. A missing manifest
/// makes the profile upload itself again from this PC; a broken one made
/// every sync of it fail ("Failed to parse manifest").
fn repair_store(store: &std::path::Path) {
  fn walk(dir: &std::path::Path, out: &mut Vec<PathBuf>) {
    if let Ok(rd) = std::fs::read_dir(dir) {
      for e in rd.flatten() {
        let p = e.path();
        if p.is_dir() {
          walk(&p, out);
        } else {
          out.push(p);
        }
      }
    }
  }
  let mut files = Vec::new();
  walk(store, &mut files);
  for f in files {
    let name = f
      .file_name()
      .map(|n| n.to_string_lossy().into_owned())
      .unwrap_or_default();
    if name.starts_with(".rclone_temp_put_") {
      let _ = std::fs::remove_file(&f);
      continue;
    }
    if name == "manifest.json" {
      let readable = std::fs::read(&f)
        .ok()
        .is_some_and(|b| serde_json::from_slice::<serde_json::Value>(&b).is_ok());
      if !readable {
        log::warn!(
          "Drive store: unreadable manifest removed path={}",
          f.display()
        );
        let _ = std::fs::remove_file(&f);
      }
    }
  }
}

/// The sync server's own key: kept, so the app's saved key still opens it
/// right after a restart (a new key each start made the first syncs fail
/// with "Invalid sync token").
fn sync_token() -> String {
  if let Some(t) = get_secret("synctoken").filter(|t| t.len() >= 32) {
    return t;
  }
  let t = random_hex(32);
  let _ = put_secret("synctoken", &t);
  t
}

fn set_error(e: Option<String>) {
  *LAST_ERROR.lock().unwrap_or_else(|p| p.into_inner()) = e;
}

fn form_body(pairs: &[(String, String)]) -> String {
  pairs
    .iter()
    .map(|(k, v)| {
      format!(
        "{}={}",
        url::form_urlencoded::byte_serialize(k.as_bytes()).collect::<String>(),
        url::form_urlencoded::byte_serialize(v.as_bytes()).collect::<String>()
      )
    })
    .collect::<Vec<_>>()
    .join("&")
}

/// The Google OAuth client baked in at build time (GitHub Actions secrets
/// MULTIFACE_GOOGLE_CLIENT_ID / MULTIFACE_GOOGLE_CLIENT_SECRET). Desktop-app
/// clients are not secret by design; they only name the app to Google.
const BUILT_IN: Option<(&str, &str)> = match (
  option_env!("MULTIFACE_GOOGLE_CLIENT_ID"),
  option_env!("MULTIFACE_GOOGLE_CLIENT_SECRET"),
) {
  (Some(id), Some(secret)) if !id.is_empty() && !secret.is_empty() => Some((id, secret)),
  _ => None,
};

/// The client to use: the built-in one, else one the user entered.
fn client() -> Option<(String, String)> {
  if let Some((id, secret)) = BUILT_IN {
    return Some((id.to_string(), secret.to_string()));
  }
  let c = load();
  let secret = get_secret("client_secret")?;
  (!c.client_id.is_empty()).then_some((c.client_id, secret))
}

fn random_hex(n: usize) -> String {
  let bytes: Vec<u8> = (0..n).map(|_| rand::rng().random()).collect();
  bytes.iter().map(|b| format!("{b:02x}")).collect()
}

#[tauri::command]
pub fn multiface_drive_status() -> DriveStatus {
  let c = load();
  let b = backup_state();
  let running = is_running();
  let phase = if !c.enabled {
    "off"
  } else if !running {
    "starting"
  } else if first_pass() == FirstPass::Going && b.last_ok == 0 {
    "restoring"
  } else if MIRRORING.load(std::sync::atomic::Ordering::SeqCst) {
    "backing_up"
  } else if OFFLINE.load(std::sync::atomic::Ordering::SeqCst) {
    "offline"
  } else if b.pending {
    "pending"
  } else {
    "done"
  };
  DriveStatus {
    client_id: c.client_id,
    email: c.email,
    built_in_client: BUILT_IN.is_some(),
    has_secret: get_secret("client_secret").is_some() || BUILT_IN.is_some(),
    authorized: get_secret("token").is_some(),
    has_password: get_secret("password").is_some(),
    enabled: c.enabled,
    running,
    rclone_installed: rclone_path().exists(),
    last_error: LAST_ERROR.lock().ok().and_then(|e| e.clone()),
    phase,
    last_backup: b.last_ok,
    pending: c.enabled && b.pending,
  }
}

// --------------------------------------------------------------- sign-in

/// Opens Google's consent page in the default browser, waits for the
/// loopback redirect and stores the refresh token sealed on this PC.
async fn oauth_flow(
  app_handle: &tauri::AppHandle,
  client_id: &str,
  client_secret: &str,
) -> Result<drive::Token, String> {
  let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
    .await
    .map_err(|e| e.to_string())?;
  let port = listener.local_addr().map_err(|e| e.to_string())?.port();
  let redirect = format!("http://127.0.0.1:{port}/");
  let verifier = random_hex(48);
  let challenge =
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
  let state = random_hex(16);
  let url = drive::auth_url(client_id, &redirect, &challenge, &state);
  {
    use tauri_plugin_opener::OpenerExt;
    app_handle
      .opener()
      .open_url(url, None::<&str>)
      .map_err(|e| e.to_string())?;
  }

  // Wait up to five minutes for the browser to come back.
  let code = tokio::time::timeout(std::time::Duration::from_secs(300), async {
    loop {
      let (mut sock, _) = listener.accept().await.map_err(|e| e.to_string())?;
      let mut buf = vec![0u8; 8192];
      let n = sock.read(&mut buf).await.unwrap_or(0);
      let req = String::from_utf8_lossy(&buf[..n]).to_string();
      let first = req.lines().next().unwrap_or("").to_string();
      let result = drive::parse_redirect(&first);
      let body = match &result {
        Ok(_) => "<h2>MultiFace: signed in.</h2><p>You can close this tab and go back to MultiFace.</p>",
        Err(_) => "<h2>MultiFace: sign-in did not finish.</h2><p>Go back to MultiFace and try again.</p>",
      };
      let _ = sock
        .write_all(
          format!(
            "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
            body.len()
          )
          .as_bytes(),
        )
        .await;
      match result {
        Ok((code, got_state)) if got_state == state => return Ok::<String, String>(code),
        Ok(_) => return Err(err("MULTIFACE_DRIVE_STATE_MISMATCH")),
        Err(e) if e == "no code" => continue, // favicon and the like
        Err(_) => return Err(err("MULTIFACE_DRIVE_DENIED")),
      }
    }
  })
  .await
  .map_err(|_| err("MULTIFACE_DRIVE_TIMEOUT"))??;

  let form = drive::token_form(client_id, client_secret, &code, &verifier, &redirect);
  let resp = reqwest::Client::new()
    .post(drive::TOKEN_URL)
    .header("Content-Type", "application/x-www-form-urlencoded")
    .body(form_body(&form))
    .send()
    .await
    .map_err(|e| e.to_string())?;
  if !resp.status().is_success() {
    let text = resp.text().await.unwrap_or_default();
    log::warn!("Drive token exchange failed body_len={}", text.len());
    return Err(err("MULTIFACE_DRIVE_TOKEN_FAILED"));
  }
  let v: serde_json::Value = resp.json().await.map_err(|e| e.to_string())?;
  let refresh = v
    .get("refresh_token")
    .and_then(|r| r.as_str())
    .unwrap_or("");
  if refresh.is_empty() {
    return Err(err("MULTIFACE_DRIVE_NO_REFRESH"));
  }
  let expires_in = v.get("expires_in").and_then(|e| e.as_u64()).unwrap_or(3600);
  let expiry = chrono::Utc::now() + chrono::Duration::seconds(expires_in as i64 - 60);
  let token = drive::Token {
    access_token: v
      .get("access_token")
      .and_then(|a| a.as_str())
      .unwrap_or("")
      .into(),
    token_type: "Bearer".into(),
    refresh_token: refresh.into(),
    expiry: expiry.to_rfc3339_opts(chrono::SecondsFormat::Secs, true),
  };
  put_secret(
    "token",
    &serde_json::to_string(&token).map_err(|e| e.to_string())?,
  )?;
  Ok(token)
}

/// The signed-in account's email address.
async fn fetch_email(access_token: &str) -> Option<String> {
  let v: serde_json::Value = reqwest::Client::new()
    .get("https://openidconnect.googleapis.com/v1/userinfo")
    .bearer_auth(access_token)
    .send()
    .await
    .ok()?
    .json()
    .await
    .ok()?;
  v.get("email").and_then(|e| e.as_str()).map(str::to_string)
}

const KEY_FILE: &str = "multiface-key.txt";

/// The account's encryption key, kept in its own app-only Drive folder: made
/// on the first PC, read on every other, so the person never types a backup
/// password.
async fn key_from_drive(access_token: &str) -> Result<String, String> {
  let http = reqwest::Client::new();
  let list: serde_json::Value = http
    .get(format!(
      "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=files(id)&q={}",
      url::form_urlencoded::byte_serialize(
        format!("name = '{KEY_FILE}' and trashed = false").as_bytes()
      )
      .collect::<String>()
    ))
    .bearer_auth(access_token)
    .send()
    .await
    .map_err(|e| e.to_string())?
    .json()
    .await
    .map_err(|e| e.to_string())?;
  if let Some(id) = list.pointer("/files/0/id").and_then(|i| i.as_str()) {
    let key = http
      .get(format!(
        "https://www.googleapis.com/drive/v3/files/{id}?alt=media"
      ))
      .bearer_auth(access_token)
      .send()
      .await
      .map_err(|e| e.to_string())?
      .text()
      .await
      .map_err(|e| e.to_string())?;
    let key = key.trim().to_string();
    if key.len() >= 32 {
      return Ok(key);
    }
  }
  let key = random_hex(32);
  let boundary = format!("mf{}", random_hex(8));
  let body = format!(
    "--{boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{{\"name\":\"{KEY_FILE}\",\"parents\":[\"appDataFolder\"]}}\r\n--{boundary}\r\nContent-Type: text/plain\r\n\r\n{key}\r\n--{boundary}--"
  );
  let r = http
    .post("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
    .bearer_auth(access_token)
    .header(
      "Content-Type",
      format!("multipart/related; boundary={boundary}"),
    )
    .body(body)
    .send()
    .await
    .map_err(|e| e.to_string())?;
  if !r.status().is_success() {
    let status = r.status().as_u16();
    let body: serde_json::Value = r.json().await.unwrap_or_default();
    let reason = body
      .pointer("/error/message")
      .and_then(|m| m.as_str())
      .unwrap_or("")
      .to_string();
    log::warn!("Drive key not saved status={status} reason=\"{reason}\"");
    return Err(
      serde_json::json!({
        "code": "MULTIFACE_DRIVE_STORAGE_FAILED",
        "params": { "status": status, "reason": reason }
      })
      .to_string(),
    );
  }
  Ok(key)
}

/// One click: sign in with Google, fetch or make the account's key, and turn
/// sync on.
#[tauri::command]
pub async fn multiface_drive_sign_in(app_handle: tauri::AppHandle) -> Result<DriveStatus, String> {
  let (id, secret) = client().ok_or_else(|| err("MULTIFACE_DRIVE_CLIENT_MISSING"))?;
  let token = oauth_flow(&app_handle, &id, &secret).await?;
  let email = fetch_email(&token.access_token).await.unwrap_or_default();
  let key = key_from_drive(&token.access_token).await?;
  put_secret("password", &key)?;
  let mut c = load();
  if !c.email.is_empty() && c.email != email {
    // Another Google account on this PC: start from its own data.
    stop_services();
  }
  c.email = email;
  if BUILT_IN.is_none() {
    c.client_id = id;
  }
  save(&c)?;
  log::info!("Google sign-in done");
  multiface_drive_enable(app_handle).await
}

/// Advanced: use your own Google OAuth client instead of the built-in one.
#[tauri::command]
pub async fn multiface_drive_authorize(
  app_handle: tauri::AppHandle,
  client_id: String,
  client_secret: String,
) -> Result<DriveStatus, String> {
  let client_id = client_id.trim().to_string();
  let client_secret = client_secret.trim().to_string();
  if client_id.is_empty() || client_secret.is_empty() {
    return Err(err("MULTIFACE_DRIVE_CLIENT_MISSING"));
  }
  put_secret("client_secret", &client_secret)?;
  let mut c = load();
  c.client_id = client_id;
  save(&c)?;
  multiface_drive_sign_in(app_handle).await
}

// ---------------------------------------------------------------- rclone

fn rclone_path() -> PathBuf {
  let name = if cfg!(windows) {
    "rclone.exe"
  } else {
    "rclone"
  };
  dir().join("bin").join(name)
}

fn rclone_platform() -> &'static str {
  if cfg!(all(windows, target_arch = "x86_64")) {
    "windows-amd64"
  } else if cfg!(all(target_os = "macos", target_arch = "aarch64")) {
    "osx-arm64"
  } else if cfg!(target_os = "macos") {
    "osx-amd64"
  } else {
    "linux-amd64"
  }
}

/// Downloads rclone from rclone.org once and checks it against the release's
/// SHA256SUMS before using it.
async fn ensure_rclone() -> Result<PathBuf, String> {
  let path = rclone_path();
  if path.exists() {
    return Ok(path);
  }
  let http = reqwest::Client::new();
  let version = http
    .get("https://downloads.rclone.org/version.txt")
    .send()
    .await
    .map_err(|e| e.to_string())?
    .text()
    .await
    .map_err(|e| e.to_string())?;
  let version = version
    .split_whitespace()
    .find(|w| w.starts_with('v'))
    .ok_or("rclone version not found")?
    .to_string();
  let file = format!("rclone-{version}-{}.zip", rclone_platform());
  let sums = http
    .get(format!("https://downloads.rclone.org/{version}/SHA256SUMS"))
    .send()
    .await
    .map_err(|e| e.to_string())?
    .text()
    .await
    .map_err(|e| e.to_string())?;
  let expected = sums
    .lines()
    .find_map(|l| {
      let mut parts = l.split_whitespace();
      let hash = parts.next()?;
      (parts.next()? == file && hash.len() == 64).then(|| hash.to_lowercase())
    })
    .ok_or("rclone checksum not found")?;
  let bytes = http
    .get(format!("https://downloads.rclone.org/{version}/{file}"))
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
  if got != expected {
    return Err(err("MULTIFACE_DRIVE_RCLONE_CHECKSUM"));
  }
  let mut zip = zip::ZipArchive::new(std::io::Cursor::new(bytes)).map_err(|e| e.to_string())?;
  let want = if cfg!(windows) {
    "rclone.exe"
  } else {
    "rclone"
  };
  let mut found = false;
  for i in 0..zip.len() {
    let mut entry = zip.by_index(i).map_err(|e| e.to_string())?;
    let name = entry.name().map(|n| n.to_string()).unwrap_or_default();
    if name.rsplit('/').next() == Some(want) {
      std::fs::create_dir_all(path.parent().unwrap_or(&dir())).map_err(|e| e.to_string())?;
      let tmp = path.with_extension("part");
      let mut out = std::fs::File::create(&tmp).map_err(|e| e.to_string())?;
      std::io::copy(&mut entry, &mut out).map_err(|e| e.to_string())?;
      drop(out);
      #[cfg(unix)]
      {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o755));
      }
      std::fs::rename(&tmp, &path).map_err(|e| e.to_string())?;
      found = true;
      break;
    }
  }
  if !found {
    return Err("rclone binary not in archive".into());
  }
  log::info!("rclone installed version={version}");
  Ok(path)
}

fn hidden(cmd: &mut std::process::Command) {
  #[cfg(windows)]
  {
    use std::os::windows::process::CommandExt;
    cmd.creation_flags(0x0800_0000);
  }
  let _ = cmd;
}

fn obscure(rclone: &PathBuf, value: &str) -> Result<String, String> {
  let mut cmd = std::process::Command::new(rclone);
  cmd.args(["obscure", "-"]);
  hidden(&mut cmd);
  cmd.stdin(std::process::Stdio::piped());
  cmd.stdout(std::process::Stdio::piped());
  cmd.stderr(std::process::Stdio::null());
  let mut child = cmd.spawn().map_err(|e| e.to_string())?;
  {
    use std::io::Write;
    let mut stdin = child.stdin.take().ok_or("no stdin")?;
    stdin
      .write_all(value.as_bytes())
      .map_err(|e| e.to_string())?;
  }
  let out = child.wait_with_output().map_err(|e| e.to_string())?;
  let s = String::from_utf8_lossy(&out.stdout).trim().to_string();
  if s.is_empty() {
    return Err("rclone obscure failed".into());
  }
  Ok(s)
}

fn port_free(port: u16) -> bool {
  port != 0 && std::net::TcpListener::bind(("127.0.0.1", port)).is_ok()
}

fn free_port() -> Result<u16, String> {
  let l = std::net::TcpListener::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
  Ok(l.local_addr().map_err(|e| e.to_string())?.port())
}

/// The salt rclone crypt adds to the password: the same on every PC for the
/// same password, so any PC can read what another wrote.
fn salt_for(password: &str) -> String {
  Sha256::digest(format!("multiface-drive-salt:{password}").as_bytes())
    .iter()
    .map(|b| format!("{b:02x}"))
    .collect()
}

fn kill_stale_rclone() {
  let pid_file = dir().join("rclone.pid");
  if let Some(pid) = std::fs::read_to_string(&pid_file)
    .ok()
    .and_then(|s| s.trim().parse::<u32>().ok())
  {
    let sys = crate::proxy_storage::process_table(
      sysinfo::RefreshKind::nothing().with_processes(sysinfo::ProcessRefreshKind::nothing()),
    );
    if let Some(p) = sys.process(sysinfo::Pid::from_u32(pid)) {
      if p.name().to_string_lossy().to_lowercase().contains("rclone") {
        p.kill();
      }
    }
  }
  let _ = std::fs::remove_file(pid_file);
}

// ------------------------------------------------------------ start / stop

async fn start_services(app_handle: &tauri::AppHandle) -> Result<(), String> {
  if is_running() {
    return Ok(());
  }
  let (client_id, secret) = client().ok_or_else(|| err("MULTIFACE_DRIVE_NOT_AUTHORIZED"))?;
  let token = get_secret("token").ok_or_else(|| err("MULTIFACE_DRIVE_NOT_AUTHORIZED"))?;
  let password = get_secret("password").ok_or_else(|| err("MULTIFACE_DRIVE_NO_PASSWORD"))?;
  let rclone = ensure_rclone().await?;
  let pw = obscure(&rclone, &password)?;
  let salt = obscure(&rclone, &salt_for(&password))?;

  // S3 keys for this run only; the sync key is kept (see `sync_token`).
  let access = random_hex(10);
  let secret_key = random_hex(20);
  let sync_token = sync_token();
  kill_stale_rclone();
  std::thread::sleep(std::time::Duration::from_millis(300));
  let mut cfg = load();
  if !port_free(cfg.s3_port) {
    cfg.s3_port = free_port()?;
  }
  if !port_free(cfg.sync_port) || cfg.sync_port == cfg.s3_port {
    cfg.sync_port = free_port()?;
  }
  save(&cfg)?;
  let (s3_port, sync_port) = (cfg.s3_port, cfg.sync_port);

  let store = dir().join("store");
  let _ = std::fs::create_dir_all(store.join(drive::BUCKET));
  let cache = crate::app_dirs::cache_dir().join("multiface-drive-serve");
  let _ = std::fs::create_dir_all(&cache);
  let env = drive::rclone_env(&client_id, &secret, &token, &pw, &salt);
  let mirror = Mirror {
    rclone: rclone.clone(),
    env: env.clone(),
    store: store.clone(),
    workdir: dir().join("mirror"),
  };

  repair_store(&store);

  let mut cmd = std::process::Command::new(&rclone);
  cmd.args(drive::rclone_serve_args(
    s3_port,
    &access,
    &secret_key,
    &store.to_string_lossy(),
    &cache.to_string_lossy(),
  ));
  cmd.env("RCLONE_CONFIG", dir().join("rclone-unused.conf"));
  cmd.env("GOMEMLIMIT", "64MiB");
  cmd.stdout(std::process::Stdio::null());
  cmd.stderr(std::process::Stdio::null());
  hidden(&mut cmd);
  let mut child = cmd.spawn().map_err(|e| e.to_string())?;
  let _ = std::fs::write(dir().join("rclone.pid"), child.id().to_string());
  log::info!("rclone started pid={} port={s3_port}", child.id());

  // Wait for rclone to listen.
  let mut ready = false;
  for _ in 0..100 {
    if tokio::net::TcpStream::connect(("127.0.0.1", s3_port))
      .await
      .is_ok()
    {
      ready = true;
      break;
    }
    if let Ok(Some(_)) = child.try_wait() {
      break;
    }
    tokio::time::sleep(std::time::Duration::from_millis(200)).await;
  }
  if !ready {
    let _ = child.kill();
    return Err(err("MULTIFACE_DRIVE_RCLONE_FAILED"));
  }

  let config = donut_sync::config::Config {
    sync_token: Some(sync_token.clone()),
    s3_endpoint: Some(format!("http://127.0.0.1:{s3_port}")),
    s3_region: Some("us-east-1".into()),
    s3_access_key_id: Some(access),
    s3_secret_access_key: Some(secret_key),
    s3_bucket: Some(drive::BUCKET.into()),
    s3_force_path_style: Some("true".into()),
    ..Default::default()
  };
  if let Err(e) = donut_sync::validate_env(&config) {
    let _ = child.kill();
    return Err(e);
  }
  let state = match donut_sync::build_state(&config).await {
    Ok(s) => s,
    Err(e) => {
      let _ = child.kill();
      log::warn!("Drive sync server failed to start err=\"{e}\"");
      return Err(err("MULTIFACE_DRIVE_STORAGE_FAILED"));
    }
  };
  let listener = tokio::net::TcpListener::bind(("127.0.0.1", sync_port))
    .await
    .map_err(|e| e.to_string())?;
  let server = tauri::async_runtime::spawn(async move {
    donut_sync::serve(listener, state, std::future::pending()).await;
  });
  log::info!("Drive sync server started port={sync_port}");

  // Point Donut's sync engine at it.
  let manager = crate::settings_manager::SettingsManager::instance();
  manager
    .save_sync_server_url(Some(drive::sync_url(sync_port)))
    .map_err(|e| e.to_string())?;
  manager
    .store_sync_token(app_handle, &sync_token)
    .await
    .map_err(|e| e.to_string())?;
  if crate::cloud_auth::CLOUD_AUTH.is_logged_in().await {
    let _ = crate::sync::account_server::set_sync_source(
      app_handle.clone(),
      crate::sync::account_server::SyncSourceKind::SelfHosted,
    )
    .await;
  }
  set_first_pass(FirstPass::Going);
  *RUNNING.lock().unwrap_or_else(|p| p.into_inner()) = Some(Running {
    rclone: child,
    server,
    mirror: mirror.clone(),
  });
  let app = app_handle.clone();
  tauri::async_runtime::spawn(run_backup(app, mirror, password));
  set_error(None);
  Ok(())
}

/// Keeps this PC and Drive the same while the app runs: once at the start
/// (which also finishes a backup the last session left), then a few seconds
/// after anything changes here, and every five minutes for other PCs' work.
async fn run_backup(app: tauri::AppHandle, mirror: Mirror, key: String) {
  const TICK: std::time::Duration = std::time::Duration::from_secs(10);
  const REMOTE_EVERY: u32 = 30;
  let mut settings_seen = None;
  let fresh = backup_state().last_ok == 0;

  // The newest from Drive first. The sync server answers meanwhile, and sync
  // starts at the latest after a minute and a half with what is here.
  let first = {
    let m = mirror.clone();
    tauri::async_runtime::spawn(async move { m.back_up().await })
  };
  let limit = std::time::Duration::from_secs(if fresh { 15 * 60 } else { 90 });
  let mut safe = match tokio::time::timeout(limit, first).await {
    Ok(Ok(stamp)) => stamp,
    _ => None,
  };
  if safe.is_some() {
    repair_store(&mirror.store);
  }
  if sync_settings(&mirror.store, &key, &mut settings_seen) {
    use tauri::Emitter;
    let _ = app.emit("multiface-restored", ());
  }
  set_first_pass(FirstPass::Over);
  if !is_running() {
    return;
  }
  enable_everything(&app).await;
  crate::sync::start_pipeline(app.clone()).await;

  let mut ticks: u32 = 0;
  let mut last = String::new();
  while is_running() {
    tokio::time::sleep(TICK).await;
    if !is_running() {
      break;
    }
    ticks += 1;
    if ticks.is_multiple_of(6) {
      enable_everything(&app).await;
    }
    sync_settings(&mirror.store, &key, &mut settings_seen);
    let stamp = mirror.stamp();
    let changed = safe.as_ref() != Some(&stamp);
    if changed && !backup_state().pending {
      set_backup_state(|s| s.pending = true);
    }
    // Wait until nothing was written for one tick, so a profile goes up whole.
    let settled = stamp == last;
    last = stamp;
    let offline = OFFLINE.load(std::sync::atomic::Ordering::SeqCst);
    let due = if offline {
      ticks.is_multiple_of(6)
    } else {
      (changed && settled) || ticks.is_multiple_of(REMOTE_EVERY)
    };
    if due {
      if let Some(s) = mirror.back_up().await {
        safe = Some(s);
      }
    }
  }
}

async fn enable_everything(app: &tauri::AppHandle) {
  enable_all_profiles(app).await;
  if let Err(e) = crate::sync::enable_sync_for_all_entities(app.clone()).await {
    log::warn!("Backup: not every proxy or group could be included err=\"{e}\"");
  }
}

/// Backs up now and waits for it: before quitting, or from the button.
#[tauri::command]
pub async fn multiface_drive_backup_now() -> Result<DriveStatus, String> {
  let mirror = RUNNING
    .lock()
    .unwrap_or_else(|p| p.into_inner())
    .as_ref()
    .map(|r| r.mirror.clone())
    .ok_or_else(|| err("MULTIFACE_DRIVE_NOT_RUNNING"))?;
  let key = get_secret("password").ok_or_else(|| err("MULTIFACE_DRIVE_NO_PASSWORD"))?;
  // A profile closed a moment ago is still being written here.
  let mut last = mirror.stamp();
  for _ in 0..20 {
    tokio::time::sleep(std::time::Duration::from_secs(2)).await;
    let s = mirror.stamp();
    if s == last {
      break;
    }
    last = s;
  }
  for _ in 0..600 {
    if !MIRRORING.load(std::sync::atomic::Ordering::SeqCst) {
      break;
    }
    tokio::time::sleep(std::time::Duration::from_secs(1)).await;
  }
  sync_settings(&mirror.store, &key, &mut None);
  for _ in 0..3 {
    if mirror.back_up().await.is_none() {
      return Err(err("MULTIFACE_DRIVE_OFFLINE"));
    }
    if !backup_state().pending {
      break;
    }
  }
  Ok(multiface_drive_status())
}

/// Turns sync on for every profile that has it off. Drive already encrypts
/// everything with the backup password, so plain mode is used.
pub async fn enable_all_profiles(app_handle: &tauri::AppHandle) {
  let Ok(profiles) = crate::profile::ProfileManager::instance().list_profiles() else {
    return;
  };
  for p in profiles {
    if p.sync_mode == crate::profile::types::SyncMode::Disabled {
      if let Err(e) =
        crate::sync::set_profile_sync_mode(app_handle.clone(), p.id.to_string(), "Regular".into())
          .await
      {
        log::warn!("Drive sync not enabled for profile={} err=\"{e}\"", p.id);
      }
    }
  }
}

/// Whether Drive sync is running now.
pub fn is_running() -> bool {
  RUNNING.lock().map(|r| r.is_some()).unwrap_or(false)
}

fn stop_services() {
  if let Some(mut r) = RUNNING.lock().unwrap_or_else(|p| p.into_inner()).take() {
    r.server.abort();
    let _ = r.rclone.kill();
    let _ = std::fs::remove_file(dir().join("rclone.pid"));
    set_first_pass(FirstPass::Idle);
    log::info!("Drive sync stopped");
    // Last changes still go up to Drive.
    let mirror = r.mirror;
    tauri::async_runtime::spawn(async move {
      mirror.run().await;
    });
  }
}

#[tauri::command]
pub async fn multiface_drive_enable(app_handle: tauri::AppHandle) -> Result<DriveStatus, String> {
  let mut c = load();
  c.enabled = true;
  save(&c)?;
  if let Err(e) = start_services(&app_handle).await {
    set_error(Some(e.clone()));
    return Err(e);
  }
  Ok(multiface_drive_status())
}

pub async fn multiface_drive_disable(app_handle: tauri::AppHandle) -> Result<DriveStatus, String> {
  let mut c = load();
  c.enabled = false;
  save(&c)?;
  stop_services();
  let manager = crate::settings_manager::SettingsManager::instance();
  let _ = manager.save_sync_server_url(None);
  let _ = manager.remove_sync_token(&app_handle).await;
  let app = app_handle.clone();
  tauri::async_runtime::spawn(async move {
    crate::sync::start_pipeline(app).await;
  });
  Ok(multiface_drive_status())
}

/// Forget the Google sign-in on this PC (the Drive data stays).
#[tauri::command]
pub async fn multiface_drive_sign_out(app_handle: tauri::AppHandle) -> Result<DriveStatus, String> {
  let _ = multiface_drive_disable(app_handle).await;
  for n in ["token", "password"] {
    let _ = std::fs::remove_file(secret_path(n));
  }
  let mut c = load();
  c.email.clear();
  let _ = save(&c);
  Ok(multiface_drive_status())
}

/// Called once at startup: brings the backup back up when it was on, and with
/// it sync itself. `false`: it is off, and Donut's own sync may start.
pub async fn start_on_launch(app_handle: &tauri::AppHandle) -> bool {
  if !load().enabled {
    return false;
  }
  set_first_pass(FirstPass::Going);
  for wait in [0u64, 15, 60, 300] {
    tokio::time::sleep(std::time::Duration::from_secs(wait)).await;
    match start_services(app_handle).await {
      Ok(()) => return true,
      Err(e) => {
        log::warn!("Google backup did not start err=\"{e}\"");
        set_error(Some(e));
        set_first_pass(FirstPass::Over);
      }
    }
  }
  true
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn settings_go_the_right_way() {
    let known = |hash: &str, at: u64| BackupState {
      settings_hash: hash.into(),
      settings_at: at,
      ..Default::default()
    };
    // First PC, nothing in Drive yet.
    assert_eq!(settings_move("a", &known("", 0), None), SettingsMove::Write);
    // A new PC takes the backup and keeps what it already has.
    assert_eq!(
      settings_move("empty", &known("", 0), Some((5, "a"))),
      SettingsMove::Take { merge: true }
    );
    // Nothing changed anywhere.
    assert_eq!(
      settings_move("a", &known("a", 5), Some((5, "a"))),
      SettingsMove::Nothing
    );
    // Changed here only, then on the other PC only, then on both.
    assert_eq!(
      settings_move("b", &known("a", 5), Some((5, "a"))),
      SettingsMove::Write
    );
    assert_eq!(
      settings_move("a", &known("a", 5), Some((9, "c"))),
      SettingsMove::Take { merge: false }
    );
    assert_eq!(
      settings_move("b", &known("a", 5), Some((9, "c"))),
      SettingsMove::Take { merge: true }
    );
    // A key removed on the other PC stays removed here.
    // An old backup never replaces newer settings.
    assert_eq!(
      settings_move("b", &known("b", 9), Some((5, "a"))),
      SettingsMove::Nothing
    );
  }
}
