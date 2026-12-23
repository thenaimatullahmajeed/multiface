//! MultiFace's own extension, written fresh for each profile at launch:
//! the send buttons on the office's Instagram and TikTok videos, the panel inside
//! YouTube Studio and Facebook's reel composer, and Auto-scroll from the
//! toolbar button. Each profile gets its own copy in its
//! own folder (so its own extension id) and its own token for the local
//! server, which serves it only that profile's videos.
//!
//! The extension adds nothing a page can probe: no resources open to pages,
//! its panels live in closed shadow roots, and it only runs on Instagram,
//! TikTok and the two upload sites (Auto-scroll is injected into the current tab on
//! request).

use std::path::PathBuf;

const BACKGROUND: &str = include_str!("../assets/ext/background.js");
const CONTENT: &str = include_str!("../assets/ext/content.js");
const SOURCE: &str = include_str!("../assets/ext/source.js");
const POPUP_HTML: &str = include_str!("../assets/ext/popup.html");
const POPUP_JS: &str = include_str!("../assets/ext/popup.js");
const ICON: &[u8] = include_bytes!("../assets/ext/icon.png");

#[cfg(test)]
fn manifest(icon: bool) -> serde_json::Value {
  manifest_for(icon, "2.0.0", "background.js", "content.js", "source.js")
}

/// The browser keeps the service worker it registered before as long as
/// the extension's version and script name stay the same, so an old copy
/// (with an old token) kept running after updates. Version and file names
/// now follow the contents: any change is a new script the browser loads.
fn manifest_for(
  icon: bool,
  version: &str,
  worker: &str,
  content: &str,
  source: &str,
) -> serde_json::Value {
  let mut m = serde_json::json!({
    "manifest_version": 3,
    "name": "MultiFace",
    "version": version,
    "description": "MultiFace tools for this profile: send your office's videos to YouTube, and Auto-scroll.",
    "permissions": ["activeTab", "scripting", "storage"],
    "host_permissions": [
      "http://127.0.0.1/*",
      "https://*.cdninstagram.com/*",
      "https://*.fbcdn.net/*",
      "https://*.tiktok.com/*",
      "https://*.tiktokcdn.com/*",
      "https://*.tiktokcdn-us.com/*",
      "https://*.tiktokcdn-eu.com/*"
    ],
    "background": { "service_worker": worker },
    "action": { "default_title": "MultiFace", "default_popup": "popup.html" },
    "content_scripts": [{
      "matches": [
        "https://studio.youtube.com/*",
        "https://business.facebook.com/*",
        "https://www.facebook.com/*"
      ],
      "js": [content],
      "run_at": "document_idle"
    }, {
      "matches": ["https://www.instagram.com/*", "https://www.tiktok.com/*"],
      "js": [source],
      "run_at": "document_idle"
    }]
  });
  if icon {
    m["icons"] = serde_json::json!({ "128": "icon.png" });
    m["action"]["default_icon"] = serde_json::json!({ "128": "icon.png" });
  }
  m
}

/// A version ("2.a.b.c", each part under 65536) and a short file tag, both
/// from the files' contents.
fn version_and_tag(parts: &[&str]) -> (String, String) {
  use sha2::{Digest, Sha256};
  let mut h = Sha256::new();
  for p in parts {
    h.update(p.as_bytes());
    h.update([0u8]);
  }
  let d = h.finalize();
  let n = |i: usize| u16::from_be_bytes([d[i], d[i + 1]]);
  (
    format!("2.{}.{}.{}", n(0), n(2), n(4)),
    d.iter().take(5).map(|b| format!("{b:02x}")).collect(),
  )
}

/// Writes the profile's extension and returns its folder for
/// `--load-extension`. `None` (logged) if anything fails; the browser then
/// starts without it.
pub async fn prepare(profile_id: &str) -> Option<String> {
  let port = match crate::multiface_feed::port().await {
    Ok(p) => p,
    Err(e) => {
      log::warn!("MultiFace extension skipped: local server err=\"{e}\"");
      return None;
    }
  };
  let token = crate::multiface_repost::token_for(profile_id);
  let dir: PathBuf = crate::app_dirs::data_dir()
    .join("multiface-ext")
    .join(profile_id);
  let write = || -> std::io::Result<()> {
    std::fs::create_dir_all(&dir)?;
    let cfg = serde_json::json!({ "base": format!("http://127.0.0.1:{port}/mf/{token}/") });
    let background = BACKGROUND.replace("__MF_CONFIG__", &cfg.to_string());
    let (version, tag) = version_and_tag(&[&background, CONTENT, SOURCE, POPUP_HTML, POPUP_JS]);
    let worker = format!("bg-{tag}.js");
    let content = format!("content-{tag}.js");
    let source = format!("source-{tag}.js");
    // Old scripts go, so only the current one can be loaded.
    if let Ok(entries) = std::fs::read_dir(&dir) {
      for e in entries.flatten() {
        let name = e.file_name().to_string_lossy().into_owned();
        let old_script = name.ends_with(".js")
          && (name.starts_with("bg-")
            || name.starts_with("content-")
            || name.starts_with("source-")
            || name == "background.js"
            || name == "content.js")
          && name != worker
          && name != content
          && name != source;
        if old_script {
          let _ = std::fs::remove_file(e.path());
        }
      }
    }
    std::fs::write(dir.join(&worker), background)?;
    std::fs::write(dir.join(&content), CONTENT)?;
    std::fs::write(dir.join(&source), SOURCE)?;
    std::fs::write(dir.join("popup.html"), POPUP_HTML)?;
    std::fs::write(dir.join("popup.js"), POPUP_JS)?;
    std::fs::write(dir.join("icon.png"), ICON)?;
    std::fs::write(
      dir.join("manifest.json"),
      serde_json::to_vec_pretty(&manifest_for(true, &version, &worker, &content, &source))
        .unwrap_or_default(),
    )?;
    log::info!("MultiFace extension ready profile={profile_id} version={version}");
    Ok(())
  };
  if let Err(e) = write() {
    log::warn!("MultiFace extension not written profile={profile_id} err=\"{e}\"");
    return None;
  }
  if !crate::extension_manager::path_is_load_extension_safe(&dir) {
    log::warn!("MultiFace extension path not usable profile={profile_id}");
    return None;
  }
  Some(dir.to_string_lossy().into_owned())
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn manifest_is_minimal() {
    let m = manifest(false);
    assert_eq!(m["manifest_version"], 3);
    assert!(m.get("web_accessible_resources").is_none());
    assert_eq!(m["host_permissions"][0], "http://127.0.0.1/*");
    // No sign-in cookies are read.
    assert!(!m["permissions"].to_string().contains("cookies"));
  }

  #[test]
  fn version_follows_contents() {
    let (v1, t1) = version_and_tag(&["a", "b"]);
    let (v2, t2) = version_and_tag(&["a", "c"]);
    assert_ne!(v1, v2);
    assert_ne!(t1, t2);
    assert_eq!(version_and_tag(&["a", "b"]).0, v1);
    assert_eq!(v1.split('.').count(), 4);
    let m = manifest_for(false, &v1, "bg-x.js", "content-x.js", "source-x.js");
    assert_eq!(m["background"]["service_worker"], "bg-x.js");
    assert_eq!(m["content_scripts"][0]["js"][0], "content-x.js");
  }

  #[test]
  fn config_placeholder_present() {
    assert!(BACKGROUND.contains("__MF_CONFIG__"));
  }

  /// Not a check of its own: the real local server and extension for the
  /// browser run in `scripts/multiface-click-check.py`.
  #[tokio::test(flavor = "multi_thread")]
  #[ignore]
  async fn serve_for_browser_check() {
    let dir = prepare("click-check").await.expect("extension");
    let out = std::env::var("MF_CHECK_OUT").expect("MF_CHECK_OUT");
    crate::multiface_repost::multiface_groq_add_key("check".into(), "gsk_check".into())
      .expect("groq key");
    std::fs::write(&out, dir).unwrap();
    while std::path::Path::new(&out).exists() {
      tokio::time::sleep(std::time::Duration::from_millis(300)).await;
    }
    let view = crate::multiface_repost::multiface_repost_get("click-check".into());
    std::fs::write(
      format!("{out}.json"),
      serde_json::to_vec_pretty(&serde_json::json!({
        "view": view,
        "record": crate::multiface_repost::multiface_repost_record(),
      }))
      .unwrap(),
    )
    .unwrap();
  }
}
