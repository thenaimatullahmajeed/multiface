//! Per-profile upload folder.
//!
//! Chromium opens its file picker in the folder stored at
//! `selectfile.last_directory` in the profile's `Default/Preferences` file.
//! Writing the client's folder there just before the profile starts makes
//! Facebook's and YouTube Studio's "Select files" open straight on that
//! client's videos.
//!
//! Chromium rewrites `Preferences` while it runs and when it closes, so this
//! must only run while the profile is closed: right before launch.

use crate::store::write_atomic;
use serde_json::{json, Map, Value};
use std::fmt;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

#[derive(Debug)]
pub enum UploadFolderError {
  /// The folder is not there (an unplugged drive, a renamed folder).
  FolderMissing(PathBuf),
  NotAFolder(PathBuf),
  /// `Preferences` exists but is not JSON. It is left untouched.
  PreferencesDamaged(PathBuf),
  Io(io::Error),
}

impl fmt::Display for UploadFolderError {
  fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
    match self {
      Self::FolderMissing(p) => write!(f, "Upload folder {} does not exist", p.display()),
      Self::NotAFolder(p) => write!(f, "{} is a file, not a folder", p.display()),
      Self::PreferencesDamaged(p) => write!(
        f,
        "Browser preferences at {} could not be read",
        p.display()
      ),
      Self::Io(e) => write!(f, "{e}"),
    }
  }
}

impl std::error::Error for UploadFolderError {}

impl From<io::Error> for UploadFolderError {
  fn from(e: io::Error) -> Self {
    Self::Io(e)
  }
}

/// `<user-data-dir>/Default/Preferences`.
pub fn preferences_path(user_data_dir: &Path) -> PathBuf {
  user_data_dir.join("Default").join("Preferences")
}

/// Points the profile's file picker at `folder`. A profile that has never
/// run gets a new `Preferences` holding only this setting; Chromium fills in
/// the rest on first start.
pub fn apply(user_data_dir: &Path, folder: &Path) -> Result<(), UploadFolderError> {
  if !folder.exists() {
    return Err(UploadFolderError::FolderMissing(folder.to_path_buf()));
  }
  if !folder.is_dir() {
    return Err(UploadFolderError::NotAFolder(folder.to_path_buf()));
  }
  let prefs_path = preferences_path(user_data_dir);
  let mut prefs = match fs::read_to_string(&prefs_path) {
    Ok(text) => serde_json::from_str::<Value>(&text)
      .ok()
      .filter(Value::is_object)
      .ok_or_else(|| UploadFolderError::PreferencesDamaged(prefs_path.clone()))?,
    Err(e) if e.kind() == io::ErrorKind::NotFound => json!({}),
    Err(e) => return Err(e.into()),
  };

  let folder_text = folder.to_string_lossy().to_string();
  let root = prefs.as_object_mut().expect("checked object");
  let select = root
    .entry("selectfile")
    .or_insert_with(|| Value::Object(Map::new()));
  if !select.is_object() {
    *select = Value::Object(Map::new());
  }
  if select.get("last_directory").and_then(Value::as_str) == Some(folder_text.as_str()) {
    return Ok(());
  }
  select
    .as_object_mut()
    .expect("object")
    .insert("last_directory".into(), json!(folder_text));

  fs::create_dir_all(prefs_path.parent().expect("has parent"))?;
  // Chromium writes Preferences compact; keep it that way.
  let bytes = serde_json::to_vec(&prefs).map_err(io::Error::other)?;
  write_atomic(&prefs_path, &bytes)?;
  Ok(())
}

/// The folder the profile's picker will open in now, if one is stored.
pub fn current(user_data_dir: &Path) -> Option<String> {
  let text = fs::read_to_string(preferences_path(user_data_dir)).ok()?;
  let prefs: Value = serde_json::from_str(&text).ok()?;
  prefs
    .get("selectfile")?
    .get("last_directory")?
    .as_str()
    .map(str::to_string)
}

#[cfg(test)]
mod tests {
  use super::*;
  use crate::store::temp_dir;

  #[test]
  fn fresh_profile_gets_a_preferences_file() {
    let root = temp_dir("upload-fresh");
    let videos = root.join("Space and Science");
    fs::create_dir_all(&videos).unwrap();
    let profile = root.join("profile");
    apply(&profile, &videos).unwrap();
    assert_eq!(
      current(&profile).as_deref(),
      Some(videos.to_string_lossy().as_ref())
    );
  }

  #[test]
  fn existing_preferences_keep_everything_else() {
    let root = temp_dir("upload-keep");
    let videos = root.join("videos");
    fs::create_dir_all(&videos).unwrap();
    let profile = root.join("profile");
    fs::create_dir_all(profile.join("Default")).unwrap();
    fs::write(
      preferences_path(&profile),
      r#"{"browser":{"window_placement":{"left":10}},"selectfile":{"last_directory":"C:\\Other","x":1}}"#,
    )
    .unwrap();
    apply(&profile, &videos).unwrap();
    let prefs: Value =
      serde_json::from_str(&fs::read_to_string(preferences_path(&profile)).unwrap()).unwrap();
    assert_eq!(prefs["browser"]["window_placement"]["left"], 10);
    assert_eq!(prefs["selectfile"]["x"], 1);
    assert_eq!(
      prefs["selectfile"]["last_directory"],
      videos.to_string_lossy().as_ref()
    );
  }

  #[test]
  fn damaged_preferences_are_not_overwritten() {
    let root = temp_dir("upload-damaged");
    let profile = root.join("profile");
    fs::create_dir_all(profile.join("Default")).unwrap();
    fs::write(preferences_path(&profile), "garbage").unwrap();
    let err = apply(&profile, &root).unwrap_err();
    assert!(matches!(err, UploadFolderError::PreferencesDamaged(_)));
    assert_eq!(
      fs::read_to_string(preferences_path(&profile)).unwrap(),
      "garbage"
    );
  }

  #[test]
  fn missing_folder_is_reported() {
    let root = temp_dir("upload-missing");
    let err = apply(&root.join("profile"), &root.join("nope")).unwrap_err();
    assert!(matches!(err, UploadFolderError::FolderMissing(_)));
  }
}
