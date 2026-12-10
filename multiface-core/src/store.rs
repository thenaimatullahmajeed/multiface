//! MultiFace's own per-profile settings, kept beside Donut's data.
//!
//! They live in one `multiface.json` in the app's data folder instead of new
//! fields on Donut's profile struct, so upstream Donut updates merge without
//! conflicts and Light Sync can carry the file as it is.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

pub const FILE_NAME: &str = "multiface.json";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StartLink {
  /// Short name on the tab bar button: "FB upload".
  pub label: String,
  pub url: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProfileSettings {
  /// Folder the file picker opens in, like `D:\Clients\Space and Science`.
  #[serde(default)]
  pub upload_folder: Option<String>,
  /// Put the picker back to `upload_folder` every time the profile opens,
  /// even after a file was picked somewhere else.
  #[serde(default = "yes")]
  pub reset_upload_folder_on_launch: bool,
  /// Names for the profile's start links. The URLs themselves stay in
  /// Donut's `start_urls`, which opens them.
  #[serde(default)]
  pub start_links: Vec<StartLink>,
}

fn yes() -> bool {
  true
}

impl Default for ProfileSettings {
  fn default() -> Self {
    Self {
      upload_folder: None,
      reset_upload_folder_on_launch: true,
      start_links: Vec::new(),
    }
  }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Store {
  #[serde(default = "version")]
  pub version: u32,
  /// Keyed by Donut's profile id.
  #[serde(default)]
  pub profiles: BTreeMap<String, ProfileSettings>,
  /// The canvas seed each profile was last seen with, so Make unique can
  /// compare a new device with every other profile without starting them.
  #[serde(default)]
  pub canvas_seeds: BTreeMap<String, String>,
}

fn version() -> u32 {
  1
}

impl Default for Store {
  fn default() -> Self {
    Self {
      version: 1,
      profiles: BTreeMap::new(),
      canvas_seeds: BTreeMap::new(),
    }
  }
}

impl Store {
  pub fn path_in(dir: &Path) -> PathBuf {
    dir.join(FILE_NAME)
  }

  /// Reads the store; a missing file is an empty store. A damaged file is an
  /// error, never silently replaced.
  pub fn load(dir: &Path) -> io::Result<Self> {
    match fs::read_to_string(Self::path_in(dir)) {
      Ok(text) => {
        serde_json::from_str(&text).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))
      }
      Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(Self::default()),
      Err(e) => Err(e),
    }
  }

  /// Writes to a temporary file first, then moves it over the old one, so a
  /// crash mid-write never leaves half a file.
  pub fn save(&self, dir: &Path) -> io::Result<()> {
    fs::create_dir_all(dir)?;
    let text = serde_json::to_string_pretty(self).map_err(io::Error::other)?;
    write_atomic(&Self::path_in(dir), text.as_bytes())
  }

  pub fn get(&self, profile_id: &str) -> ProfileSettings {
    self.profiles.get(profile_id).cloned().unwrap_or_default()
  }

  pub fn set(&mut self, profile_id: &str, settings: ProfileSettings) {
    if settings == ProfileSettings::default() {
      self.profiles.remove(profile_id);
    } else {
      self.profiles.insert(profile_id.to_string(), settings);
    }
  }

  /// Drops settings of profiles that no longer exist.
  pub fn retain(&mut self, live_ids: &[String]) {
    self.profiles.retain(|id, _| live_ids.contains(id));
    self.canvas_seeds.retain(|id, _| live_ids.contains(id));
  }

  /// Records the canvas seed a profile was seen with. Returns whether it
  /// changed.
  pub fn remember_canvas_seed(&mut self, profile_id: &str, seed: &str) -> bool {
    if seed.is_empty() || self.canvas_seeds.get(profile_id).map(String::as_str) == Some(seed) {
      return false;
    }
    self
      .canvas_seeds
      .insert(profile_id.to_string(), seed.to_string());
    true
  }

  /// Every remembered canvas seed except this profile's own.
  pub fn canvas_seeds_except(&self, profile_id: &str) -> Vec<String> {
    self
      .canvas_seeds
      .iter()
      .filter(|(id, _)| id.as_str() != profile_id)
      .map(|(_, seed)| seed.clone())
      .collect()
  }
}

pub(crate) fn write_atomic(path: &Path, bytes: &[u8]) -> io::Result<()> {
  let tmp = path.with_extension(format!(
    "{}tmp",
    path
      .extension()
      .and_then(|e| e.to_str())
      .map(|e| format!("{e}."))
      .unwrap_or_default()
  ));
  fs::write(&tmp, bytes)?;
  fs::rename(&tmp, path).inspect_err(|_| {
    let _ = fs::remove_file(&tmp);
  })
}

#[cfg(test)]
pub(crate) fn temp_dir(name: &str) -> PathBuf {
  let dir = std::env::temp_dir().join(format!(
    "multiface-test-{name}-{}-{}",
    std::process::id(),
    crate::rng::Rng::from_entropy().hex(8)
  ));
  fs::create_dir_all(&dir).unwrap();
  dir
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn missing_file_is_empty_store() {
    let dir = temp_dir("store-missing");
    assert_eq!(Store::load(&dir).unwrap(), Store::default());
  }

  #[test]
  fn round_trips_and_defaults() {
    let dir = temp_dir("store-roundtrip");
    let mut store = Store::default();
    store.set(
      "p1",
      ProfileSettings {
        upload_folder: Some(r"D:\Clients\Space and Science".into()),
        start_links: vec![StartLink {
          label: "YT Studio".into(),
          url: "https://studio.youtube.com".into(),
        }],
        ..Default::default()
      },
    );
    store.save(&dir).unwrap();
    let back = Store::load(&dir).unwrap();
    assert_eq!(back, store);
    assert!(back.get("p1").reset_upload_folder_on_launch);
    assert_eq!(back.get("nobody"), ProfileSettings::default());
  }

  #[test]
  fn default_settings_are_not_stored() {
    let mut store = Store::default();
    store.set("p1", ProfileSettings::default());
    assert!(store.profiles.is_empty());
  }

  #[test]
  fn damaged_file_is_an_error_not_a_wipe() {
    let dir = temp_dir("store-damaged");
    fs::write(Store::path_in(&dir), "{ not json").unwrap();
    assert!(Store::load(&dir).is_err());
    assert_eq!(
      fs::read_to_string(Store::path_in(&dir)).unwrap(),
      "{ not json"
    );
  }

  #[test]
  fn canvas_seeds_are_remembered_per_profile() {
    let mut store = Store::default();
    assert!(store.remember_canvas_seed("a", "s1"));
    assert!(!store.remember_canvas_seed("a", "s1"));
    assert!(store.remember_canvas_seed("b", "s2"));
    assert_eq!(store.canvas_seeds_except("a"), vec!["s2"]);
  }

  #[test]
  fn retain_drops_deleted_profiles() {
    let mut store = Store::default();
    for id in ["a", "b"] {
      store.set(
        id,
        ProfileSettings {
          upload_folder: Some("x".into()),
          ..Default::default()
        },
      );
    }
    store.retain(&["b".to_string()]);
    assert_eq!(store.profiles.keys().collect::<Vec<_>>(), vec!["b"]);
  }
}
