//! MultiFace's own extension, written fresh for each profile at launch:
//! the Repost panel inside YouTube Studio and Facebook's reel composer, and
//! Auto-scroll from the toolbar button. Each profile gets its own copy in its
//! own folder (so its own extension id) and its own token for the local
//! server, which serves it only that profile's videos.
//!
//! The extension adds nothing a page can probe: no resources open to pages,
//! its panel lives in a closed shadow root, and it only runs on the two
//! upload sites (Auto-scroll is injected into the current tab on request).

use std::path::PathBuf;

const BACKGROUND: &str = include_str!("../assets/ext/background.js");
const CONTENT: &str = include_str!("../assets/ext/content.js");
const POPUP_HTML: &str = include_str!("../assets/ext/popup.html");
const POPUP_JS: &str = include_str!("../assets/ext/popup.js");

fn manifest(icon: bool) -> serde_json::Value {
  let mut m = serde_json::json!({
    "manifest_version": 3,
    "name": "MultiFace",
    "version": "2.0.0",
    "description": "MultiFace tools for this profile: Repost panel and Auto-scroll.",
    "permissions": ["activeTab", "scripting", "cookies", "alarms"],
    "host_permissions": [
      "http://127.0.0.1/*",
      "https://*.instagram.com/*",
      "https://*.tiktok.com/*",
      "https://*.cdninstagram.com/*",
      "https://*.fbcdn.net/*",
      "https://*.tiktokcdn.com/*",
      "https://*.tiktokcdn-us.com/*",
      "https://*.tiktokv.com/*"
    ],
    "background": { "service_worker": "background.js" },
    "action": { "default_title": "MultiFace", "default_popup": "popup.html" },
    "content_scripts": [{
      "matches": [
        "https://studio.youtube.com/*",
        "https://business.facebook.com/*",
        "https://www.facebook.com/*"
      ],
      "js": ["content.js"],
      "run_at": "document_idle"
    }]
  });
  if icon {
    m["icons"] = serde_json::json!({ "128": "icon.png" });
    m["action"]["default_icon"] = serde_json::json!({ "128": "icon.png" });
  }
  m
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
    std::fs::write(
      dir.join("background.js"),
      BACKGROUND.replace("__MF_CONFIG__", &cfg.to_string()),
    )?;
    std::fs::write(dir.join("content.js"), CONTENT)?;
    std::fs::write(dir.join("popup.html"), POPUP_HTML)?;
    std::fs::write(dir.join("popup.js"), POPUP_JS)?;
    std::fs::write(
      dir.join("manifest.json"),
      serde_json::to_vec_pretty(&manifest(false)).unwrap_or_default(),
    )?;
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
  }

  #[test]
  fn config_placeholder_present() {
    assert!(BACKGROUND.contains("__MF_CONFIG__"));
  }
}
