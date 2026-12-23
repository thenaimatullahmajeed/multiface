//! Google Drive sync: the pieces that need no network.
//!
//! MultiFace syncs with Donut's own sync engine, pointed at a sync server
//! that runs inside the app. That server stores objects through `rclone serve
//! s3`, which keeps them, encrypted with the user's backup password, in the
//! app-only folder of the user's Google Drive (`drive.appfolder` scope: the
//! app can't see any other file).

use serde::{Deserialize, Serialize};

pub const AUTH_URL: &str = "https://accounts.google.com/o/oauth2/v2/auth";
pub const TOKEN_URL: &str = "https://oauth2.googleapis.com/token";
/// Sign-in identity (name and email) plus the app-only Drive folder; all
/// three are non-sensitive scopes.
pub const SCOPE: &str = "openid email https://www.googleapis.com/auth/drive.appfolder";
/// Folder inside the app-only area that holds everything.
pub const ROOT: &str = "multiface";
pub const BUCKET: &str = "profiles";

fn enc(s: &str) -> String {
  let mut out = String::new();
  for b in s.bytes() {
    match b {
      b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(b as char),
      _ => out.push_str(&format!("%{b:02X}")),
    }
  }
  out
}

/// The consent page address (authorization code flow with PKCE, loopback
/// redirect, offline access so a refresh token comes back).
pub fn auth_url(client_id: &str, redirect: &str, challenge: &str, state: &str) -> String {
  format!(
    "{AUTH_URL}?client_id={}&redirect_uri={}&response_type=code&scope={}&code_challenge={}&code_challenge_method=S256&state={}&access_type=offline&prompt=consent",
    enc(client_id),
    enc(redirect),
    enc(SCOPE),
    enc(challenge),
    enc(state),
  )
}

/// Form body for exchanging the code.
pub fn token_form(
  client_id: &str,
  secret: &str,
  code: &str,
  verifier: &str,
  redirect: &str,
) -> Vec<(String, String)> {
  [
    ("client_id", client_id),
    ("client_secret", secret),
    ("code", code),
    ("code_verifier", verifier),
    ("grant_type", "authorization_code"),
    ("redirect_uri", redirect),
  ]
  .iter()
  .map(|(k, v)| (k.to_string(), v.to_string()))
  .collect()
}

/// Reads `code` and `state` from the first line of the loopback request
/// (`GET /?code=...&state=... HTTP/1.1`). An `error` parameter is returned
/// as `Err`.
pub fn parse_redirect(request_line: &str) -> Result<(String, String), String> {
  let target = request_line
    .split_whitespace()
    .nth(1)
    .ok_or("empty request")?;
  let query = target.split_once('?').map(|(_, q)| q).unwrap_or("");
  let mut code = None;
  let mut state = None;
  for pair in query.split('&') {
    let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
    let v = decode(v);
    match k {
      "code" => code = Some(v),
      "state" => state = Some(v),
      "error" => return Err(v),
      _ => {}
    }
  }
  match (code, state) {
    (Some(c), Some(s)) if !c.is_empty() => Ok((c, s)),
    _ => Err("no code".into()),
  }
}

fn decode(s: &str) -> String {
  let bytes = s.as_bytes();
  let mut out = Vec::with_capacity(bytes.len());
  let mut i = 0;
  while i < bytes.len() {
    match bytes[i] {
      b'+' => out.push(b' '),
      b'%' if i + 2 < bytes.len() => {
        let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).ok();
        match hex.and_then(|h| u8::from_str_radix(h, 16).ok()) {
          Some(b) => {
            out.push(b);
            i += 2;
          }
          None => out.push(b'%'),
        }
      }
      b => out.push(b),
    }
    i += 1;
  }
  String::from_utf8_lossy(&out).into_owned()
}

/// What Google returns on a code exchange, kept as rclone expects it.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Token {
  pub access_token: String,
  #[serde(default)]
  pub token_type: String,
  #[serde(default)]
  pub refresh_token: String,
  /// RFC 3339, as rclone stores it.
  #[serde(default)]
  pub expiry: String,
}

/// rclone configuration given through the environment, so nothing is written
/// to an rclone config file: `gd` is the Drive app folder, `mf` encrypts
/// names and contents into it with the backup password.
pub fn rclone_env(
  client_id: &str,
  client_secret: &str,
  token_json: &str,
  obscured_password: &str,
  obscured_salt: &str,
) -> Vec<(String, String)> {
  let v = [
    ("RCLONE_CONFIG_GD_TYPE", "drive"),
    ("RCLONE_CONFIG_GD_CLIENT_ID", client_id),
    ("RCLONE_CONFIG_GD_CLIENT_SECRET", client_secret),
    ("RCLONE_CONFIG_GD_SCOPE", "drive.appfolder"),
    ("RCLONE_CONFIG_GD_ROOT_FOLDER_ID", "appDataFolder"),
    ("RCLONE_CONFIG_GD_TOKEN", token_json),
    ("RCLONE_CONFIG_MF_TYPE", "crypt"),
    ("RCLONE_CONFIG_MF_REMOTE", "gd:multiface"),
    ("RCLONE_CONFIG_MF_PASSWORD", obscured_password),
    ("RCLONE_CONFIG_MF_PASSWORD2", obscured_salt),
    ("RCLONE_CONFIG_MF_FILENAME_ENCRYPTION", "standard"),
    ("RCLONE_CONFIG_MF_DIRECTORY_NAME_ENCRYPTION", "true"),
  ];
  v.iter()
    .map(|(k, val)| (k.to_string(), val.to_string()))
    .collect()
}

/// `rclone serve s3` arguments: local only, over a folder on this PC, with a
/// key pair the embedded sync server signs with. Serving straight from Drive
/// left uploads half-finished (rclone's temporary files never renamed into
/// place), so the sync server now works on a local folder, the setup
/// donut-sync itself is tested with, and [`rclone_bisync_args`] mirrors that
/// folder to Drive.
pub fn rclone_serve_args(
  port: u16,
  access_key: &str,
  secret_key: &str,
  store_dir: &str,
  cache_dir: &str,
) -> Vec<String> {
  [
    "serve",
    "s3",
    store_dir,
    "--addr",
    &format!("127.0.0.1:{port}"),
    "--auth-key",
    &format!("{access_key},{secret_key}"),
    "--force-path-style",
    "--vfs-cache-mode",
    "writes",
    "--cache-dir",
    cache_dir,
    // Into the folder at once, so the mirror sees every finished upload.
    "--vfs-write-back",
    "0s",
    // The mirror adds files from other PCs: list them within seconds.
    "--dir-cache-time",
    "5s",
    // Light on memory: files are on this PC, nothing needs read-ahead.
    "--buffer-size",
    "0",
    "--use-mmap",
    "--log-level",
    "NOTICE",
  ]
  .iter()
  .map(|s| s.to_string())
  .collect()
}

/// Names that are rclone's own unfinished uploads: never mirrored.
pub const TEMP_PATTERN: &str = ".rclone_temp_put_*";

/// `rclone bisync` arguments: the local folder and the encrypted Drive folder
/// kept the same both ways, the newer copy winning a conflict. `resync` is
/// the first run (or a run after the mirror's state was lost): it merges both
/// sides instead of comparing with the last run.
pub fn rclone_bisync_args(store_dir: &str, workdir: &str, resync: bool) -> Vec<String> {
  let mut v: Vec<String> = [
    "bisync",
    store_dir,
    "mf:",
    "--workdir",
    workdir,
    "--exclude",
    TEMP_PATTERN,
    "--compare",
    "size,modtime",
    "--conflict-resolve",
    "newer",
    "--conflict-loser",
    "delete",
    "--resilient",
    "--recover",
    "--max-lock",
    "5m",
    "--max-delete",
    "90",
    "--create-empty-src-dirs",
    "--drive-pacer-min-sleep",
    "10ms",
    // One listing instead of one per folder, and small buffers.
    "--fast-list",
    "--buffer-size",
    "1M",
    "--use-mmap",
    "--log-level",
    "NOTICE",
  ]
  .iter()
  .map(|s| s.to_string())
  .collect();
  if resync {
    v.extend(["--resync", "--resync-mode", "newer"].map(String::from));
  }
  v
}

pub fn sync_url(port: u16) -> String {
  format!("http://127.0.0.1:{port}")
}

/// A password is long enough to protect a backup that sits in the cloud.
pub fn password_ok(pw: &str) -> bool {
  pw.chars().count() >= 8
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn auth_url_has_pkce_and_offline() {
    let u = auth_url(
      "id.apps.googleusercontent.com",
      "http://127.0.0.1:5555/",
      "abc",
      "st8",
    );
    assert!(u.starts_with(AUTH_URL));
    assert!(u.contains("code_challenge=abc"));
    assert!(u.contains("code_challenge_method=S256"));
    assert!(u.contains("access_type=offline"));
    assert!(u.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A5555%2F"));
    assert!(u.contains("drive.appfolder"));
  }

  #[test]
  fn redirect_parsing() {
    assert_eq!(
      parse_redirect("GET /?state=x%2Fy&code=4%2F0Ab+c HTTP/1.1").unwrap(),
      ("4/0Ab c".to_string(), "x/y".to_string())
    );
    assert_eq!(
      parse_redirect("GET /?error=access_denied&state=s HTTP/1.1").unwrap_err(),
      "access_denied"
    );
    assert!(parse_redirect("GET /favicon.ico HTTP/1.1").is_err());
  }

  #[test]
  fn serve_is_local_and_bisync_mirrors_to_drive() {
    let a = rclone_serve_args(5000, "k", "s", "/store", "/cache");
    assert_eq!(&a[..3], ["serve", "s3", "/store"]);
    assert!(!a.iter().any(|x| x == "mf:"));
    assert!(a.iter().any(|x| x == "--force-path-style"));
    let b = rclone_bisync_args("/store", "/work", false);
    assert_eq!(&b[..3], ["bisync", "/store", "mf:"]);
    assert!(b.iter().any(|x| x == TEMP_PATTERN));
    assert!(!b.iter().any(|x| x == "--resync"));
    assert!(rclone_bisync_args("/store", "/work", true)
      .iter()
      .any(|x| x == "--resync"));
  }

  #[test]
  fn rclone_env_uses_app_folder_and_crypt() {
    let env = rclone_env("id", "sec", "{}", "p1", "p2");
    let get = |k: &str| env.iter().find(|(a, _)| a == k).map(|(_, b)| b.as_str());
    assert_eq!(
      get("RCLONE_CONFIG_GD_ROOT_FOLDER_ID"),
      Some("appDataFolder")
    );
    assert_eq!(get("RCLONE_CONFIG_GD_SCOPE"), Some("drive.appfolder"));
    assert_eq!(get("RCLONE_CONFIG_MF_TYPE"), Some("crypt"));
    assert_eq!(get("RCLONE_CONFIG_MF_PASSWORD"), Some("p1"));
  }

  #[test]
  fn serve_args_are_local_only() {
    let a = rclone_serve_args(4000, "ak", "sk", "C:/store", "C:/cache");
    assert!(a.join(" ").contains("--addr 127.0.0.1:4000"));
    assert!(a.join(" ").contains("--auth-key ak,sk"));
    assert_eq!(sync_url(4100), "http://127.0.0.1:4100");
    assert!(!password_ok("short"));
    assert!(password_ok("long enough"));
  }
}
