//! The Autopilot Test Feed, served by MultiFace itself on 127.0.0.1, so any
//! browser on this PC (a MultiFace profile or ixBrowser) opens the very same
//! page. The page is built into the app; its test videos and pictures come
//! from the public multiface-releases repository once and stay cached.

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
  let mut buf = vec![0u8; 8192];
  let n = match sock.read(&mut buf).await {
    Ok(n) if n > 0 => n,
    _ => return,
  };
  let req = String::from_utf8_lossy(&buf[..n]).to_string();
  let mut lines = req.lines();
  let first = lines.next().unwrap_or("");
  let target = first.split_whitespace().nth(1).unwrap_or("/");
  let path = target.split('?').next().unwrap_or("/");
  let range = lines
    .find(|l| l.to_ascii_lowercase().starts_with("range:"))
    .and_then(|l| l.split_once('='))
    .map(|(_, r)| r.trim().to_string());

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
  let port = match PORT.get() {
    Some(p) => *p,
    None => {
      let p = start().await?;
      *PORT.get_or_init(|| p)
    }
  };
  Ok(format!("http://127.0.0.1:{port}/feed/"))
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
