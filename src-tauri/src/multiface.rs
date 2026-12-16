//! MultiFace by Naimat: the app side of `multiface-core`.
//!
//! The rules live in the `multiface-core` crate, tested on their own. This
//! module only reads Donut's profiles, calls those rules, and stores the
//! results back through Donut's own profile manager, so every change still
//! goes through the same checks a change from Donut's own screens does.
//!
//! Commands:
//! - `multiface_parse_proxies`: a pasted line or list → proxy fields.
//! - `multiface_get_settings` / `multiface_set_settings`: upload folder and
//!   named start links of one profile.
//! - `multiface_host_gpus`: the real graphics cards of this PC.
//! - `multiface_check_profile`: the Validity Checker report.
//! - `multiface_find_duplicates`: profiles that would look like one device.
//! - `multiface_make_unique`: a new device, redrawn until it fits this PC,
//!   with a residential GPS point.
//!
//! And one hook, [`before_launch`], that points the file picker at the
//! profile's upload folder just before the browser starts.

use crate::profile::{BrowserProfile, ProfileManager};
use crate::proxy_manager::PROXY_MANAGER;
use crate::wayfern_manager::{WayfernConfig, WayfernManager};
use multiface_core::duplicates::{find_duplicates, DuplicateGroup, ProfileFingerprint};
use multiface_core::host::{parse_windows_video_controllers, GpuVendor, HostGpu};
use multiface_core::proxy::{parse_proxy_list, ParsedLine, ProxyScheme};
use multiface_core::rng::Rng;
use multiface_core::store::{ProfileSettings, StartLink, Store};
use multiface_core::unique::{self, UniqueInputs, MAX_REDRAWS};
use multiface_core::validity::{self, CheckContext, ExitInfo, HostOs, Report};
use serde::Serialize;
use serde_json::{json, Map, Value};
use std::path::Path;
use std::sync::{Mutex, OnceLock};

/// One lock for every read-modify-write of `multiface.json`.
static STORE_LOCK: Mutex<()> = Mutex::new(());

fn store_dir() -> std::path::PathBuf {
  crate::app_dirs::data_dir()
}

fn load_store() -> Result<Store, String> {
  Store::load(&store_dir()).map_err(|e| format!("MultiFace settings could not be read: {e}"))
}

fn find_profile(profile_id: &str) -> Result<BrowserProfile, String> {
  ProfileManager::instance()
    .find_profile(profile_id)
    .map_err(|e| e.to_string())
}

fn host_os() -> HostOs {
  match crate::profile::types::get_host_os().as_str() {
    "windows" => HostOs::Windows,
    "macos" => HostOs::Macos,
    _ => HostOs::Linux,
  }
}

// --- Proxies ----------------------------------------------------------------

#[tauri::command]
pub fn multiface_parse_proxies(text: String) -> Vec<ParsedLine> {
  parse_proxy_list(&text)
}

fn proxy_scheme(profile: &BrowserProfile) -> Option<ProxyScheme> {
  let settings = PROXY_MANAGER.get_proxy_settings_by_id(profile.proxy_id.as_deref()?)?;
  match settings.proxy_type.to_ascii_lowercase().as_str() {
    "http" => Some(ProxyScheme::Http),
    "https" => Some(ProxyScheme::Https),
    "socks4" => Some(ProxyScheme::Socks4),
    "socks5" | "socks5h" => Some(ProxyScheme::Socks5),
    _ => None,
  }
}

// --- Per-profile settings ---------------------------------------------------

#[tauri::command]
pub fn multiface_get_settings(profile_id: String) -> Result<ProfileSettings, String> {
  Ok(load_store()?.get(&profile_id))
}

/// Saves the profile's MultiFace settings. Named start links also become the
/// profile's start URLs, which Donut opens as tabs at launch.
#[tauri::command]
pub fn multiface_set_settings(
  profile_id: String,
  settings: ProfileSettings,
) -> Result<ProfileSettings, String> {
  let profile = find_profile(&profile_id)?;
  let mut settings = settings;
  settings.upload_folder = settings
    .upload_folder
    .map(|f| f.trim().to_string())
    .filter(|f| !f.is_empty());
  if let Some(folder) = &settings.upload_folder {
    if !Path::new(folder).is_dir() {
      return Err(format!("The folder {folder} does not exist"));
    }
  }
  settings.start_links.retain(|l| !l.url.trim().is_empty());
  for link in &mut settings.start_links {
    link.url = link.url.trim().to_string();
    link.label = link.label.trim().to_string();
  }

  let urls: Vec<String> = settings.start_links.iter().map(|l| l.url.clone()).collect();
  if !urls.is_empty() || !profile.start_urls.is_empty() {
    ProfileManager::instance()
      .update_profile_start_urls(&profile_id, urls)
      .map_err(|e| e.to_string())?;
  }

  let _guard = STORE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
  let mut store = load_store()?;
  store.set(&profile_id, settings.clone());
  store
    .save(&store_dir())
    .map_err(|e| format!("MultiFace settings could not be saved: {e}"))?;
  Ok(settings)
}

/// Adds start links (label, url) a feature needs, keeping the user's own,
/// and points the upload folder at `folder` when the user chose none.
pub fn ensure_start_links(profile_id: &str, wanted: &[(&str, &str)], folder: Option<&Path>) {
  let current = {
    let _guard = STORE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    load_store().map(|s| s.get(profile_id)).unwrap_or_default()
  };
  let mut next = current.clone();
  for (label, url) in wanted {
    if !next.start_links.iter().any(|l| l.url == *url) {
      next.start_links.push(StartLink {
        label: label.to_string(),
        url: url.to_string(),
      });
    }
  }
  if next.upload_folder.is_none() {
    if let Some(f) = folder.filter(|f| f.is_dir()) {
      next.upload_folder = Some(f.to_string_lossy().into_owned());
    }
  }
  if next != current {
    if let Err(e) = multiface_set_settings(profile_id.to_string(), next) {
      log::warn!("Start links not saved profile={profile_id} err=\"{e}\"");
    }
  }
}

/// Points the file picker at the profile's upload folder. Called just before
/// the browser starts; never fails the launch, only reports.
pub fn before_launch(profile: &BrowserProfile, data_dir: &Path) {
  let settings = match load_store() {
    Ok(store) => store.get(&profile.id.to_string()),
    Err(e) => {
      log::warn!(
        "MultiFace store unreadable at launch profile={} err=\"{e}\"",
        profile.id
      );
      return;
    }
  };
  let Some(folder) = settings.upload_folder else {
    return;
  };
  let folder_path = Path::new(&folder);
  let already = multiface_core::upload_folder::current(data_dir);
  if !settings.reset_upload_folder_on_launch && already.is_some() {
    return;
  }
  match multiface_core::upload_folder::apply(data_dir, folder_path) {
    Ok(()) => log::info!("Upload folder set profile={}", profile.id),
    Err(e) => {
      log::warn!("Upload folder not set profile={} err=\"{e}\"", profile.id);
      let _ = crate::events::emit(
        "multiface-warning",
        json!({ "profile_id": profile.id.to_string(), "message": e.to_string() }),
      );
    }
  }
}

// --- Host ---------------------------------------------------------------------

static HOST_GPUS: OnceLock<Vec<HostGpu>> = OnceLock::new();

/// This PC's graphics cards, read once per run.
pub fn host_gpus() -> &'static [HostGpu] {
  HOST_GPUS.get_or_init(read_host_gpus)
}

#[cfg(target_os = "windows")]
fn read_host_gpus() -> Vec<HostGpu> {
  use std::os::windows::process::CommandExt;
  const CREATE_NO_WINDOW: u32 = 0x0800_0000;
  let output = std::process::Command::new("powershell")
    .args([
      "-NoProfile",
      "-NonInteractive",
      "-Command",
      "Get-CimInstance Win32_VideoController | Select-Object Name,PNPDeviceID | ConvertTo-Json -Compress",
    ])
    .creation_flags(CREATE_NO_WINDOW)
    .output();
  match output {
    Ok(out) if out.status.success() => {
      parse_windows_video_controllers(&String::from_utf8_lossy(&out.stdout))
    }
    Ok(out) => {
      log::warn!("GPU list failed status={}", out.status);
      Vec::new()
    }
    Err(e) => {
      log::warn!("GPU list failed err=\"{e}\"");
      Vec::new()
    }
  }
}

#[cfg(not(target_os = "windows"))]
fn read_host_gpus() -> Vec<HostGpu> {
  // Only Windows is read for now; elsewhere the GPU check reports "unknown".
  let _ = parse_windows_video_controllers;
  Vec::new()
}

fn host_vendors() -> Vec<GpuVendor> {
  let mut vendors: Vec<GpuVendor> = host_gpus().iter().map(|g| g.vendor).collect();
  vendors.dedup();
  vendors
}

#[tauri::command]
pub fn multiface_host_gpus() -> Vec<HostGpu> {
  host_gpus().to_vec()
}

// --- Fingerprints -------------------------------------------------------------

async fn fingerprint_of(profile: &BrowserProfile) -> Result<Value, String> {
  let text = WayfernManager::instance()
    .profile_fingerprint(profile)
    .await?
    .ok_or_else(|| {
      "This profile has no fingerprint yet. Open it once, or press Make unique.".to_string()
    })?;
  serde_json::from_str(&text).map_err(|e| format!("Fingerprint could not be read: {e}"))
}

/// Remembers the canvas seed a profile showed, for later Make unique runs.
fn remember_seed(profile_id: &str, fingerprint: &Value) {
  let Some(seed) = fingerprint.get("canvasNoiseSeed").and_then(Value::as_str) else {
    return;
  };
  let _guard = STORE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
  let Ok(mut store) = load_store() else {
    return;
  };
  if store.remember_canvas_seed(profile_id, seed) {
    if let Err(e) = store.save(&store_dir()) {
      log::warn!("Canvas seed not remembered profile={profile_id} err=\"{e}\"");
    }
  }
}

/// Where the profile's proxy comes out, measured through the proxy itself
/// (cached by Donut for 30 minutes).
async fn exit_of(profile: &BrowserProfile) -> Option<ExitInfo> {
  let key = crate::fingerprint_consistency::exit_cache_key(profile)?;
  let upstream = profile
    .proxy_id
    .as_deref()
    .and_then(|id| PROXY_MANAGER.get_proxy_settings_by_id(id));
  let result =
    crate::fingerprint_consistency::probe_and_check_consistency(profile, upstream.as_ref(), &key)
      .await
      .ok()?;
  let ip = result.exit_ip.clone()?;
  let geo = crate::geolocation::get_geolocation(&ip).ok();
  Some(ExitInfo {
    country_code: result.exit_country_code.clone(),
    city: crate::geolocation::lookup_place(&ip).0,
    timezone: result
      .exit_timezone
      .clone()
      .or_else(|| geo.as_ref().map(|g| g.timezone.clone())),
    latitude: geo.as_ref().map(|g| g.latitude),
    longitude: geo.as_ref().map(|g| g.longitude),
    ip: Some(ip),
  })
}

fn context_for(profile: &BrowserProfile, exit: Option<ExitInfo>) -> CheckContext {
  CheckContext {
    host_os: host_os(),
    host_gpu_vendors: host_vendors(),
    exit,
    proxy_scheme: proxy_scheme(profile),
    webrtc_mode: profile
      .wayfern_config
      .as_ref()
      .and_then(|c| c.webrtc_mode.clone()),
    dns_leak: None,
    touch_device: false,
    // Wayfern draws canvas and WebGL with SwiftShader on the CPU.
    software_rendering: profile.browser == "wayfern",
  }
}

#[derive(Serialize)]
pub struct ProfileCheck {
  pub report: Report,
  pub exit: Option<ExitInfo>,
  pub host_gpus: Vec<HostGpu>,
}

#[tauri::command]
pub async fn multiface_check_profile(profile_id: String) -> Result<ProfileCheck, String> {
  let profile = find_profile(&profile_id)?;
  let fingerprint = fingerprint_of(&profile).await?;
  remember_seed(&profile_id, &fingerprint);
  let exit = exit_of(&profile).await;
  let report = validity::check(&fingerprint, &context_for(&profile, exit.clone()));
  Ok(ProfileCheck {
    report,
    exit,
    host_gpus: host_gpus().to_vec(),
  })
}

#[tauri::command]
pub async fn multiface_find_duplicates() -> Result<Vec<DuplicateGroup>, String> {
  let profiles = ProfileManager::instance()
    .list_profiles()
    .map_err(|e| e.to_string())?;
  let mut fingerprints = Vec::new();
  for profile in profiles.into_iter().filter(|p| p.browser == "wayfern") {
    match fingerprint_of(&profile).await {
      Ok(fingerprint) => {
        remember_seed(&profile.id.to_string(), &fingerprint);
        fingerprints.push(ProfileFingerprint {
          id: profile.id.to_string(),
          name: profile.name.clone(),
          fingerprint,
        })
      }
      Err(e) => log::debug!("Duplicate check skipped profile={} err=\"{e}\"", profile.id),
    }
  }
  Ok(find_duplicates(&fingerprints))
}

#[derive(Serialize)]
pub struct MakeUniqueOutcome {
  /// How many devices Wayfern generated for this press.
  pub devices_drawn: u32,
  /// Set when the last device still has a GPU maker this PC does not have.
  pub warning: Option<String>,
  pub check: Option<ProfileCheck>,
}

/// A new device for the profile, drawn again (at most `MAX_REDRAWS` times)
/// while its GPU maker is not on this PC or its canvas matches another
/// profile's, then a residential GPS point near the exit city.
///
/// Only Wayfern's own new-device generation and the location are changed:
/// no fingerprint field is edited by hand, so this works on Donut's free plan.
#[tauri::command]
pub async fn multiface_make_unique(
  app_handle: tauri::AppHandle,
  profile_id: String,
) -> Result<MakeUniqueOutcome, String> {
  let profile = find_profile(&profile_id)?;
  if profile.browser != "wayfern" {
    return Err("Make unique works on Wayfern profiles".into());
  }
  if crate::profile::trash::is_running_locally(&profile) {
    return Err(crate::backend_error("PROFILE_RUNNING"));
  }

  let used_canvas_seeds = load_store()?.canvas_seeds_except(&profile_id);

  let mut rng = Rng::from_entropy();
  let mut config = profile.wayfern_config.clone().unwrap_or_default();
  let mut drawn = 0;
  let mut warning = None;
  let mut overrides = Map::new();

  while drawn < MAX_REDRAWS {
    ProfileManager::instance()
      .generate_device(&app_handle, &profile, &mut config)
      .await?;
    drawn += 1;

    let preview = BrowserProfile {
      wayfern_config: Some(config.clone()),
      ..profile.clone()
    };
    let fingerprint = fingerprint_of(&preview).await.unwrap_or_else(|_| json!({}));
    let location = WayfernManager::stored_object(config.location.as_deref());
    let inputs = UniqueInputs {
      used_canvas_seeds: used_canvas_seeds.clone(),
      host_gpu_vendors: host_vendors(),
      software_rendering: true,
      // Wayfern's generated location is the exit city's centre.
      exit_latitude: location.get("latitude").and_then(Value::as_f64),
      exit_longitude: location.get("longitude").and_then(Value::as_f64),
    };
    let plan = unique::plan(&mut rng, &fingerprint, &inputs);
    overrides = plan.overrides;
    warning = plan.redraw_reason;
    if warning.is_none() {
      break;
    }
    log::info!(
      "Make unique redraw profile={} attempt={drawn} reason=\"{}\"",
      profile.id,
      warning.as_deref().unwrap_or_default()
    );
  }

  write_overrides(&mut config, &overrides);
  ProfileManager::instance()
    .update_wayfern_config(app_handle, &profile_id, config)
    .await
    .map_err(|e| e.to_string())?;

  let check = multiface_check_profile(profile_id).await.ok();
  Ok(MakeUniqueOutcome {
    devices_drawn: drawn,
    warning,
    check,
  })
}

/// Writes the planned GPS into the profile's location. Only location keys
/// are taken; anything else in `overrides` is ignored.
fn write_overrides(config: &mut WayfernConfig, overrides: &Map<String, Value>) {
  let mut location = WayfernManager::stored_object(config.location.as_deref());
  for (key, value) in overrides {
    if matches!(key.as_str(), "latitude" | "longitude" | "accuracy") {
      location.insert(key.clone(), value.clone());
    }
  }
  config.location = (!location.is_empty()).then(|| Value::Object(location).to_string());
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn overrides_land_in_the_right_fields() {
    let mut config = WayfernConfig {
      location: Some(
        r#"{"timezone":"America/Chicago","latitude":32.7767,"longitude":-96.797}"#.into(),
      ),
      ..Default::default()
    };
    let mut o = Map::new();
    o.insert("canvasNoiseSeed".into(), json!("abc"));
    o.insert("latitude".into(), json!(32.861437));
    o.insert("accuracy".into(), json!(1137));
    write_overrides(&mut config, &o);
    let location: Value = serde_json::from_str(config.location.as_deref().unwrap()).unwrap();
    assert!(config.identity_overrides.is_none());
    assert!(location.get("canvasNoiseSeed").is_none());
    assert_eq!(location["timezone"], "America/Chicago");
    assert_eq!(location["latitude"], 32.861437);
    assert_eq!(location["accuracy"], 1137);
  }
}
