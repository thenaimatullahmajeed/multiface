//! MultiFace's local server on 127.0.0.1:
//!
//! - `/feed/`: the Autopilot Test Feed, so any browser on this PC (a
//!   MultiFace profile or ixBrowser) opens the very same page. The page is
//!   built into the app; its test videos and pictures come from the public
//!   multiface-releases repository once and stay cached.
//! - `/mf/<token>/…`: what a profile's MultiFace extension needs for Repost
//!   (today's videos, the files, marking uploads). Each profile has its own
//!   token and reaches only its own videos.

use std::path::PathBuf;
use std::sync::OnceLock;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};

const PAGE: &str = include_str!("../assets/multiface-feed.html");
const RAW: &str =
  "https://raw.githubusercontent.com/thenaimatullahmajeed/multiface-releases/main/feed/";
const PREFERRED_PORT: u16 = 47812;

static PORT: OnceLock<u16> = OnceLock::new();
static FETCH_LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

fn cache_dir() -> PathBuf {
  crate::app_dirs::cache_dir().join("multiface-feed")
}

/// `v/clip1.webm` or `t/clip1-2.jpg`, nothing else.
fn safe_asset(path: &str) -> Option<String> {
  let (dir, name) = path.split_once('/')?;
  if !(dir == "v" || dir == "t") {
    return None;
  }
  let ok = !name.is_empty()
    && name.len() < 64
    && name
      .chars()
      .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '.')
    && !name.starts_with('.')
    && (name.ends_with(".webm") || name.ends_with(".jpg"));
  ok.then(|| format!("{dir}/{name}"))
}

async fn ensure_asset(rel: &str) -> Option<PathBuf> {
  let file = cache_dir().join(rel);
  if file.exists() {
    return Some(file);
  }
  let _g = FETCH_LOCK.lock().await;
  if file.exists() {
    return Some(file);
  }
  let bytes = reqwest::Client::new()
    .get(format!("{RAW}{rel}"))
    .send()
    .await
    .ok()
    .filter(|r| r.status().is_success())?
    .bytes()
    .await
    .ok()?;
  std::fs::create_dir_all(file.parent()?).ok()?;
  let tmp = file.with_extension("part");
  std::fs::write(&tmp, &bytes).ok()?;
  std::fs::rename(&tmp, &file).ok()?;
  Some(file)
}

async fn respond(mut sock: tokio::net::TcpStream) {
  // The request head first.
  let mut buf: Vec<u8> = Vec::with_capacity(16 * 1024);
  let mut chunk = vec![0u8; 64 * 1024];
  let head_end = loop {
    if let Some(i) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
      break i;
    }
    if buf.len() > 64 * 1024 {
      return;
    }
    match sock.read(&mut chunk).await {
      Ok(n) if n > 0 => buf.extend_from_slice(&chunk[..n]),
      _ => return,
    }
  };
  let head = String::from_utf8_lossy(&buf[..head_end]).to_string();
  let mut body_bytes = buf[head_end + 4..].to_vec();
  let want: usize = head
    .lines()
    .find_map(|l| {
      let (k, v) = l.split_once(':')?;
      k.trim()
        .eq_ignore_ascii_case("content-length")
        .then(|| v.trim().parse().ok())?
    })
    .unwrap_or(0);
  let mut lines = head.lines();
  let first = lines.next().unwrap_or("").to_string();
  let method = first.split_whitespace().next().unwrap_or("GET").to_string();
  let target = first.split_whitespace().nth(1).unwrap_or("/");
  let path = target.split('?').next().unwrap_or("/").to_string();
  let range = lines
    .find(|l| l.to_ascii_lowercase().starts_with("range:"))
    .and_then(|l| l.split_once('='))
    .map(|(_, r)| r.trim().to_string());

  if let Some(rest) = path.strip_prefix("/mf/") {
    // A video the browser downloaded: stream it straight to disk.
    let parts: Vec<&str> = rest.split('/').collect();
    if method == "POST" && parts.get(1) == Some(&"video") {
      let Some(profile_id) = crate::multiface_repost::profile_for_token(parts[0]) else {
        send(sock, "403 Forbidden", "text/plain", b"").await;
        return;
      };
      let id = parts.get(2).copied().unwrap_or("").to_string();
      if !crate::multiface_repost::expects(&profile_id, &id) {
        send(sock, "404 Not Found", "text/plain", b"").await;
        return;
      }
      let out = crate::multiface_repost::raw_path(&profile_id, &id);
      if let Some(dir) = out.parent() {
        let _ = std::fs::create_dir_all(dir);
      }
      let Ok(mut f) = tokio::fs::File::create(&out).await else {
        send(sock, "500 Internal Server Error", "text/plain", b"").await;
        return;
      };
      use tokio::io::AsyncWriteExt as _;
      let mut got = body_bytes.len();
      if f.write_all(&body_bytes).await.is_err() {
        return;
      }
      while got < want {
        match sock.read(&mut chunk).await {
          Ok(n) if n > 0 => {
            if f.write_all(&chunk[..n]).await.is_err() {
              return;
            }
            got += n;
          }
          _ => break,
        }
      }
      let _ = f.flush().await;
      drop(f);
      if got >= want && want > 0 {
        crate::multiface_repost::video_received(&profile_id, &id);
        send_json(sock, &serde_json::json!({ "ok": true })).await;
      } else {
        let _ = std::fs::remove_file(&out);
        send(sock, "400 Bad Request", "text/plain", b"").await;
      }
      return;
    }
    // Other bodies are small JSON (posts list up to a few MB).
    while body_bytes.len() < want.min(16 * 1024 * 1024) {
      match sock.read(&mut chunk).await {
        Ok(n) if n > 0 => body_bytes.extend_from_slice(&chunk[..n]),
        _ => break,
      }
    }
    let body = String::from_utf8_lossy(&body_bytes).to_string();
    api(sock, &method, rest, range.as_deref(), &body).await;
    return;
  }
  let path = path.as_str();
  if path == "/" || path == "/feed" || path == "/feed/" || path == "/feed/index.html" {
    if path == "/" || path == "/feed" {
      let _ = sock
        .write_all(b"HTTP/1.1 302 Found\r\nLocation: /feed/\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
        .await;
      return;
    }
    let head = format!(
      "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
      PAGE.len()
    );
    let _ = sock.write_all(head.as_bytes()).await;
    let _ = sock.write_all(PAGE.as_bytes()).await;
    return;
  }
  let Some(rel) = path.strip_prefix("/feed/").and_then(safe_asset) else {
    let _ = sock
      .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
      .await;
    return;
  };
  let Some(file) = ensure_asset(&rel).await else {
    let _ = sock
      .write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
      .await;
    return;
  };
  let Ok(mut f) = tokio::fs::File::open(&file).await else {
    return;
  };
  let len = f.metadata().await.map(|m| m.len()).unwrap_or(0);
  let ctype = if rel.ends_with(".webm") {
    "video/webm"
  } else {
    "image/jpeg"
  };
  let (start, end) = range
    .as_deref()
    .and_then(|r| {
      let (a, b) = r.split_once('-')?;
      let a: u64 = a.parse().ok()?;
      let b: u64 = if b.is_empty() {
        len.saturating_sub(1)
      } else {
        b.parse().ok()?
      };
      (a <= b && b < len).then_some((a, b))
    })
    .unwrap_or((0, len.saturating_sub(1)));
  let partial = range.is_some() && len > 0;
  let count = if len == 0 { 0 } else { end - start + 1 };
  let head = if partial {
    format!(
      "HTTP/1.1 206 Partial Content\r\nContent-Type: {ctype}\r\nAccept-Ranges: bytes\r\nContent-Range: bytes {start}-{end}/{len}\r\nContent-Length: {count}\r\nCache-Control: max-age=86400\r\nConnection: close\r\n\r\n"
    )
  } else {
    format!(
      "HTTP/1.1 200 OK\r\nContent-Type: {ctype}\r\nAccept-Ranges: bytes\r\nContent-Length: {len}\r\nCache-Control: max-age=86400\r\nConnection: close\r\n\r\n"
    )
  };
  if sock.write_all(head.as_bytes()).await.is_err() {
    return;
  }
  if f.seek(std::io::SeekFrom::Start(start)).await.is_err() {
    return;
  }
  let mut left = count;
  let mut chunk = vec![0u8; 64 * 1024];
  while left > 0 {
    let want = chunk.len().min(left as usize);
    let Ok(n) = f.read(&mut chunk[..want]).await else {
      return;
    };
    if n == 0 || sock.write_all(&chunk[..n]).await.is_err() {
      return;
    }
    left -= n as u64;
  }
}

async fn send(mut sock: tokio::net::TcpStream, status: &str, ctype: &str, body: &[u8]) {
  let head = format!(
    "HTTP/1.1 {status}\r\nX-MultiFace: 1\r\nContent-Type: {ctype}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
    body.len()
  );
  let _ = sock.write_all(head.as_bytes()).await;
  let _ = sock.write_all(body).await;
}

async fn send_json(sock: tokio::net::TcpStream, v: &serde_json::Value) {
  send(sock, "200 OK", "application/json", v.to_string().as_bytes()).await;
}

/// Serves a file with byte ranges (the extension reads videos in parts).
async fn send_file(
  mut sock: tokio::net::TcpStream,
  file: &std::path::Path,
  ctype: &str,
  range: Option<&str>,
) {
  let Ok(mut f) = tokio::fs::File::open(file).await else {
    send(sock, "404 Not Found", "text/plain", b"").await;
    return;
  };
  let len = f.metadata().await.map(|m| m.len()).unwrap_or(0);
  let (start, end) = range
    .and_then(|r| {
      let (a, b) = r.split_once('-')?;
      let a: u64 = a.parse().ok()?;
      let b: u64 = if b.is_empty() {
        len.saturating_sub(1)
      } else {
        b.parse::<u64>().ok()?.min(len.saturating_sub(1))
      };
      (a <= b && a < len).then_some((a, b))
    })
    .unwrap_or((0, len.saturating_sub(1)));
  let partial = range.is_some() && len > 0;
  let count = if len == 0 { 0 } else { end - start + 1 };
  let head = if partial {
    format!("HTTP/1.1 206 Partial Content\r\nContent-Type: {ctype}\r\nAccept-Ranges: bytes\r\nContent-Range: bytes {start}-{end}/{len}\r\nContent-Length: {count}\r\nConnection: close\r\n\r\n")
  } else {
    format!("HTTP/1.1 200 OK\r\nContent-Type: {ctype}\r\nAccept-Ranges: bytes\r\nContent-Length: {len}\r\nConnection: close\r\n\r\n")
  };
  if sock.write_all(head.as_bytes()).await.is_err()
    || f.seek(std::io::SeekFrom::Start(start)).await.is_err()
  {
    return;
  }
  let mut left = count;
  let mut chunk = vec![0u8; 256 * 1024];
  while left > 0 {
    let want = chunk.len().min(left as usize);
    let Ok(n) = f.read(&mut chunk[..want]).await else {
      return;
    };
    if n == 0 || sock.write_all(&chunk[..n]).await.is_err() {
      return;
    }
    left -= n as u64;
  }
}

fn destination(name: &str) -> multiface_core::repost::Destination {
  if name == "facebook" {
    multiface_core::repost::Destination::Facebook
  } else {
    multiface_core::repost::Destination::Youtube
  }
}

async fn api(
  sock: tokio::net::TcpStream,
  method: &str,
  rest: &str,
  range: Option<&str>,
  body: &str,
) {
  use crate::multiface_repost as rp;
  let parts: Vec<&str> = rest.split('/').collect();
  let Some(profile_id) = parts.first().and_then(|t| rp::profile_for_token(t)) else {
    log::warn!(
      "Extension request refused, unknown token prefix={}",
      parts
        .first()
        .map(|t| t.chars().take(6).collect::<String>())
        .unwrap_or_default()
    );
    send(sock, "403 Forbidden", "text/plain", b"").await;
    return;
  };
  {
    // One line per profile and run, so the log shows the extension got here.
    static SEEN: std::sync::Mutex<Option<std::collections::HashSet<String>>> =
      std::sync::Mutex::new(None);
    let mut seen = SEEN.lock().unwrap_or_else(|p| p.into_inner());
    if seen
      .get_or_insert_with(Default::default)
      .insert(profile_id.clone())
    {
      log::info!("Extension connected profile={profile_id}");
    }
  }
  let item = |i: usize| parts.get(i).map(|s| s.to_string()).unwrap_or_default();
  match (method, parts.get(1).copied().unwrap_or("")) {
    ("GET", "queue") => {
      let view = rp::multiface_repost_get(profile_id.clone());
      let name = crate::profile::ProfileManager::instance()
        .find_profile(&profile_id)
        .map(|p| p.name)
        .unwrap_or_default();
      send_json(sock, &serde_json::json!({ "profile": name, "view": view })).await;
    }
    ("GET", "file") => {
      let view = rp::multiface_repost_get(profile_id);
      let id = item(2);
      match view
        .queue
        .iter()
        .find(|q| q.id == id && q.checker_ok)
        .and_then(|q| q.file.clone())
      {
        Some(f) => send_file(sock, std::path::Path::new(&f), "video/mp4", range).await,
        None => send(sock, "404 Not Found", "text/plain", b"").await,
      }
    }
    ("GET", "thumb") => {
      let view = rp::multiface_repost_get(profile_id);
      let id = item(2);
      match view
        .queue
        .iter()
        .find(|q| q.id == id)
        .and_then(|q| q.thumb_file.clone())
      {
        Some(f) => send_file(sock, std::path::Path::new(&f), "image/jpeg", None).await,
        None => send(sock, "404 Not Found", "text/plain", b"").await,
      }
    }
    // The video the person clicked on Instagram.
    ("POST", "pick") => {
      let answer = match serde_json::from_str::<rp::Picked>(body.trim()) {
        Ok(p) => match rp::pick(&profile_id, p) {
          Ok(download) => serde_json::json!({ "ok": true, "download": download }),
          Err(e) => serde_json::json!({ "ok": false, "error": e }),
        },
        Err(_) => serde_json::json!({ "ok": false, "error": "bad request" }),
      };
      send_json(sock, &answer).await;
    }
    ("POST", "account") => {
      // `tiktok:name` arrives with its colon escaped.
      let name = item(2);
      let name = urlencoding::decode(&name)
        .map(|n| n.into_owned())
        .unwrap_or(name.clone());
      rp::multiface_repost_account_add(name);
      send_json(sock, &serde_json::json!({ "ok": true })).await;
    }
    ("POST", "progress") => {
      rp::download_progress(&profile_id, &item(2), body.trim().parse().unwrap_or(0.0));
      send_json(sock, &serde_json::json!({ "ok": true })).await;
    }
    ("POST", "failed") => {
      rp::download_failed(&profile_id, &item(2), body.trim());
      send_json(sock, &serde_json::json!({ "ok": true })).await;
    }
    ("POST", "thumb") => {
      use base64::Engine as _;
      if let Ok(b) = base64::engine::general_purpose::STANDARD.decode(body.trim()) {
        rp::save_thumb(&profile_id, &item(2), &b);
      }
      send_json(sock, &serde_json::json!({ "ok": true })).await;
    }
    ("POST", "mark") => {
      let v = rp::mark(&profile_id, &item(2), destination(&item(3)), item(4) == "1");
      send_json(sock, &serde_json::json!({ "view": v })).await;
    }
    ("POST", "published") => {
      let url = body.trim();
      let url = if url.starts_with("https://") && url.len() < 300 {
        url
      } else {
        ""
      };
      rp::published(&profile_id, &item(2), destination(&item(3)), url);
      send_json(sock, &serde_json::json!({ "ok": true })).await;
    }
    ("POST", "remove") => {
      let v = rp::multiface_repost_remove(profile_id, item(2));
      send_json(sock, &serde_json::json!({ "view": v })).await;
    }
    ("POST", "rewrite") => {
      rp::rewrite(&profile_id, &item(2)).await;
      let v = rp::multiface_repost_get(profile_id);
      send_json(sock, &serde_json::json!({ "view": v })).await;
    }
    ("POST", "login") => {
      rp::login_seen(&profile_id, &item(2), item(3) == "1");
      send_json(sock, &serde_json::json!({ "ok": true })).await;
    }
    ("POST", "title") => {
      match rp::multiface_repost_choose_title(profile_id, item(2), body.trim().to_string()) {
        Ok(v) => send_json(sock, &serde_json::json!({ "view": v })).await,
        Err(e) => {
          send(
            sock,
            "500 Internal Server Error",
            "text/plain",
            e.as_bytes(),
          )
          .await
        }
      }
    }
    _ => send(sock, "404 Not Found", "text/plain", b"").await,
  }
}

/// The local server's port (starts it on first use).
pub async fn port() -> Result<u16, String> {
  match PORT.get() {
    Some(p) => Ok(*p),
    None => {
      let p = start().await?;
      Ok(*PORT.get_or_init(|| p))
    }
  }
}

async fn start() -> Result<u16, String> {
  let listener = match tokio::net::TcpListener::bind(("127.0.0.1", PREFERRED_PORT)).await {
    Ok(l) => l,
    Err(_) => tokio::net::TcpListener::bind("127.0.0.1:0")
      .await
      .map_err(|e| e.to_string())?,
  };
  let port = listener.local_addr().map_err(|e| e.to_string())?.port();
  tauri::async_runtime::spawn(async move {
    while let Ok((sock, _)) = listener.accept().await {
      tauri::async_runtime::spawn(respond(sock));
    }
  });
  log::info!("Test feed server started port={port}");
  Ok(port)
}

/// The feed's address on this PC (starts the little server on first use).
#[tauri::command]
pub async fn multiface_feed_base() -> Result<String, String> {
  Ok(format!("http://127.0.0.1:{}/feed/", port().await?))
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn only_feed_assets() {
    assert_eq!(safe_asset("v/clip1.webm").as_deref(), Some("v/clip1.webm"));
    assert_eq!(safe_asset("t/hd1-2.jpg").as_deref(), Some("t/hd1-2.jpg"));
    assert!(safe_asset("v/../x.webm").is_none());
    assert!(safe_asset("x/clip1.webm").is_none());
    assert!(safe_asset("v/clip1.exe").is_none());
    assert!(safe_asset("v/").is_none());
  }

  #[test]
  fn page_is_built_in() {
    assert!(PAGE.contains("MultiFace Autopilot"));
  }
}
