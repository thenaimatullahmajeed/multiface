//! MultiFace window features that follow the profiles' browser windows:
//!
//! - Taskbar: each running profile gets its own taskbar group with its
//!   initials icon, and its name in front of the window title.
//! - Repost side panel: a slim MultiFace window that appears beside the
//!   browser while YouTube Studio or Meta Business Suite is in front, and
//!   steps aside otherwise.
//!
//! The Windows calls are in `multiface_win.rs`; on other systems the panel
//! only opens by hand and the taskbar is left alone.

use serde::Serialize;
use std::sync::Mutex;
use tauri::{Emitter, Manager};

pub const PANEL_LABEL: &str = "repost-panel";
const PANEL_WIDTH: f64 = 400.0;

#[derive(Default)]
struct PanelState {
  profile_id: Option<String>,
  pinned: bool,
  visible: bool,
}

static PANEL: Mutex<PanelState> = Mutex::new(PanelState {
  profile_id: None,
  pinned: false,
  visible: false,
});

#[derive(Serialize, Clone)]
pub struct PanelInfo {
  profile_id: Option<String>,
  profile_name: Option<String>,
  pinned: bool,
}

fn info() -> PanelInfo {
  let (id, pinned) = {
    let p = PANEL.lock().unwrap_or_else(|e| e.into_inner());
    (p.profile_id.clone(), p.pinned)
  };
  let name = id.as_deref().and_then(|id| {
    crate::profile::ProfileManager::instance()
      .find_profile(id)
      .ok()
      .map(|p| p.name)
  });
  PanelInfo {
    profile_id: id,
    profile_name: name,
    pinned,
  }
}

#[tauri::command]
pub fn multiface_panel_current() -> PanelInfo {
  info()
}

fn panel_window(app: &tauri::AppHandle) -> Option<tauri::WebviewWindow> {
  if let Some(w) = app.get_webview_window(PANEL_LABEL) {
    return Some(w);
  }
  tauri::WebviewWindowBuilder::new(
    app,
    PANEL_LABEL,
    tauri::WebviewUrl::App("index.html?panel=repost".into()),
  )
  .title("MultiFace Repost")
  .inner_size(PANEL_WIDTH, 720.0)
  .min_inner_size(320.0, 300.0)
  .always_on_top(true)
  .skip_taskbar(true)
  .focused(false)
  .visible(false)
  .build()
  .map_err(|e| log::warn!("Repost panel window failed err=\"{e}\""))
  .ok()
}

/// Shows the panel for `profile_id`, next to `rect` (screen pixels) when
/// given.
fn show(app: &tauri::AppHandle, profile_id: &str, rect: Option<(i32, i32, i32, i32)>) {
  let changed = {
    let mut p = PANEL.lock().unwrap_or_else(|e| e.into_inner());
    let changed = p.profile_id.as_deref() != Some(profile_id) || !p.visible;
    p.profile_id = Some(profile_id.to_string());
    p.visible = true;
    changed
  };
  let Some(w) = panel_window(app) else { return };
  if changed {
    if let Some((l, t, r, b)) = rect {
      let scale = w.scale_factor().unwrap_or(1.0);
      let width = (PANEL_WIDTH * scale) as i32;
      let height = (b - t).max(400);
      // Inside the browser's right edge, where both upload pages leave room.
      let x = (r - width - (8.0 * scale) as i32).max(l);
      let _ = w.set_size(tauri::PhysicalSize::new(
        width as u32,
        (height - (16.0 * scale) as i32).max(300) as u32,
      ));
      let _ = w.set_position(tauri::PhysicalPosition::new(x, t + (8.0 * scale) as i32));
    }
    let _ = w.show();
    let _ = app.emit_to(PANEL_LABEL, "multiface-panel", info());
  }
}

fn hide(app: &tauri::AppHandle) {
  let was = {
    let mut p = PANEL.lock().unwrap_or_else(|e| e.into_inner());
    let was = p.visible;
    p.visible = false;
    was
  };
  if was {
    if let Some(w) = app.get_webview_window(PANEL_LABEL) {
      let _ = w.hide();
    }
  }
}

/// Opens the panel by hand (the button in the profile's Repost section);
/// it stays until closed.
#[tauri::command]
pub fn multiface_panel_open(app_handle: tauri::AppHandle, profile_id: String) {
  PANEL.lock().unwrap_or_else(|e| e.into_inner()).pinned = true;
  show(&app_handle, &profile_id, None);
  let _ = app_handle.emit_to(PANEL_LABEL, "multiface-panel", info());
}

#[tauri::command]
pub fn multiface_panel_close(app_handle: tauri::AppHandle) {
  PANEL.lock().unwrap_or_else(|e| e.into_inner()).pinned = false;
  hide(&app_handle);
}

// ------------------------------------------------------------- auto-scroll

static SCROLL: Mutex<Option<(String, std::sync::Arc<std::sync::atomic::AtomicBool>)>> =
  Mutex::new(None);

/// Which profile is auto-scrolling now, if any.
#[tauri::command]
pub fn multiface_autoscroll_status() -> Option<String> {
  SCROLL
    .lock()
    .ok()
    .and_then(|s| s.as_ref().map(|(id, _)| id.clone()))
}

#[tauri::command]
pub fn multiface_autoscroll_stop() {
  if let Some((_, stop)) = SCROLL.lock().unwrap_or_else(|e| e.into_inner()).take() {
    stop.store(true, std::sync::atomic::Ordering::Relaxed);
  }
}

/// Scrolls the profile's browser window down with the mouse wheel, like a
/// person reading: `speed` 1 (slow) to 3 (fast), optional random pauses.
/// Works on whatever page is open. Esc, Stop, or closing the profile ends it.
#[tauri::command]
pub fn multiface_autoscroll_start(
  profile_id: String,
  speed: u32,
  pauses: bool,
) -> Result<(), String> {
  multiface_autoscroll_stop();
  #[cfg(not(windows))]
  {
    let _ = (profile_id, speed, pauses);
    Err(serde_json::json!({ "code": "MULTIFACE_WINDOWS_ONLY" }).to_string())
  }
  #[cfg(windows)]
  {
    let stop = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
    *SCROLL.lock().unwrap_or_else(|e| e.into_inner()) = Some((profile_id.clone(), stop.clone()));
    std::thread::Builder::new()
      .name("multiface-autoscroll".into())
      .spawn(move || watch::autoscroll(profile_id, speed.clamp(1, 3), pauses, stop))
      .map_err(|e| e.to_string())?;
    Ok(())
  }
}

/// Titles of the pages the panel belongs to.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn is_upload_page(title: &str) -> bool {
  let t = title.to_lowercase();
  t.contains("youtube studio") || t.contains("meta business suite") || t.contains("create reel")
}

#[cfg(windows)]
mod watch {
  use super::*;
  use crate::multiface_win as win;
  use multiface_core::icon;
  use std::collections::{HashMap, HashSet};
  use std::time::{Duration, Instant};

  struct Running {
    id: String,
    name: String,
  }

  fn running_profiles() -> HashMap<u32, Running> {
    use sysinfo::{ProcessRefreshKind, ProcessesToUpdate, RefreshKind};
    let mut out = HashMap::new();
    let Ok(profiles) = crate::profile::ProfileManager::instance().list_profiles() else {
      return out;
    };
    let roots: Vec<(u32, String, String)> = profiles
      .iter()
      .filter_map(|p| {
        p.process_id
          .map(|pid| (pid, p.id.to_string(), p.name.clone()))
      })
      .collect();
    if roots.is_empty() {
      return out;
    }
    let mut sys = crate::proxy_storage::process_table(RefreshKind::nothing());
    sys.refresh_processes_specifics(ProcessesToUpdate::All, true, ProcessRefreshKind::nothing());
    let procs: Vec<multiface_core::bench::Proc> = sys
      .processes()
      .values()
      .map(|p| multiface_core::bench::Proc {
        pid: p.pid().as_u32(),
        parent: p.parent().map(|x| x.as_u32()),
        name: String::new(),
        cpu_one_core: 0.0,
        mem_bytes: 0,
      })
      .collect();
    for (pid, id, name) in roots {
      for p in multiface_core::bench::tree(&procs, &[pid]) {
        out.insert(
          p,
          Running {
            id: id.clone(),
            name: name.clone(),
          },
        );
      }
    }
    out
  }

  struct Icons {
    small: isize,
    big: isize,
    path: String,
  }

  fn icons_for(
    cache: &mut HashMap<String, Icons>,
    id: &str,
    name: &str,
  ) -> Option<(isize, isize, String)> {
    let key = format!("{id}:{name}");
    if let Some(i) = cache.get(&key) {
      return Some((i.small, i.big, i.path.clone()));
    }
    let ini = icon::initials(name);
    let bg = icon::colour_for(id);
    let small = win::make_icon(&icon::ico_image(&icon::draw(&ini, bg, 16), 16), 16)?;
    let big = win::make_icon(&icon::ico_image(&icon::draw(&ini, bg, 32), 32), 32)?;
    let dir = crate::app_dirs::data_dir().join("multiface-icons");
    let _ = std::fs::create_dir_all(&dir);
    let path = dir.join(format!("{id}.ico"));
    let _ = std::fs::write(&path, icon::ico_file(&ini, bg, &[16, 32, 48, 256]));
    let path = path.to_string_lossy().into_owned();
    cache.insert(
      key,
      Icons {
        small,
        big,
        path: path.clone(),
      },
    );
    Some((small, big, path))
  }

  pub fn run(app: tauri::AppHandle) {
    win::init_com();
    let me = std::process::id();
    let exe = std::env::current_exe()
      .map(|p| p.to_string_lossy().into_owned())
      .unwrap_or_default();
    let mut map: HashMap<u32, Running> = HashMap::new();
    let mut last_scan = Instant::now() - Duration::from_secs(10);
    let mut identity_done: HashSet<isize> = HashSet::new();
    let mut last_icons = Instant::now() - Duration::from_secs(60);
    let mut icons: HashMap<String, Icons> = HashMap::new();
    loop {
      std::thread::sleep(Duration::from_millis(700));
      if last_scan.elapsed() > Duration::from_secs(3) {
        map = running_profiles();
        last_scan = Instant::now();
      }

      // Taskbar: title prefix every tick; identity once per window; icons
      // again now and then, as the browser can set its own.
      if !map.is_empty() {
        let pids: HashSet<u32> = map.keys().copied().collect();
        let refresh_icons = last_icons.elapsed() > Duration::from_secs(15);
        for w in win::windows_of(&pids) {
          let Some(r) = map.get(&w.pid) else { continue };
          let want = icon::prefixed_title(&r.name, &w.title);
          if want != w.title && !w.title.is_empty() {
            win::set_title(w.hwnd, &want);
          }
          if let Some((small, big, path)) = icons_for(&mut icons, &r.id, &r.name) {
            if identity_done.insert(w.hwnd) {
              let app_id = format!("MultiFace.Profile.{}", r.id);
              if let Err(e) = win::set_taskbar_identity(w.hwnd, &app_id, &r.name, &path, &exe) {
                log::debug!("Taskbar identity not set err=\"{e}\"");
              }
              win::set_icons(w.hwnd, small, big);
            } else if refresh_icons {
              win::set_icons(w.hwnd, small, big);
            }
          }
        }
        if refresh_icons {
          last_icons = Instant::now();
        }
      }

      // Panel.
      let Some(fg) = win::foreground() else {
        continue;
      };
      if fg.pid == me {
        continue; // MultiFace itself (or the panel) is in front: leave it.
      }
      let pinned = PANEL.lock().map(|p| p.pinned).unwrap_or(false);
      match map.get(&fg.pid) {
        Some(r) if is_upload_page(&fg.title) && repost_on(&r.id) => {
          show(&app, &r.id, Some(fg.rect));
        }
        _ if pinned => {}
        _ => hide(&app),
      }
    }
  }

  pub fn autoscroll(
    profile_id: String,
    speed: u32,
    pauses: bool,
    stop: std::sync::Arc<std::sync::atomic::AtomicBool>,
  ) {
    use std::sync::atomic::Ordering;
    let mut rng = multiface_core::rng::Rng::from_entropy();
    let mut steps: u32 = 0;
    log::info!("Auto-scroll started profile={profile_id}");
    while !stop.load(Ordering::Relaxed) {
      if win::esc_pressed() {
        break;
      }
      let map = running_profiles();
      let pids: HashSet<u32> = map
        .iter()
        .filter(|(_, r)| r.id == profile_id)
        .map(|(p, _)| *p)
        .collect();
      if pids.is_empty() {
        break;
      }
      let wins = win::windows_of(&pids);
      let fg = win::foreground();
      let target = wins
        .iter()
        .find(|w| fg.as_ref().map(|f| f.hwnd == w.hwnd).unwrap_or(false))
        .or_else(|| wins.first());
      if let Some(w) = target {
        let (l, t, r, b) = w.rect;
        let x = l + (r - l) / 2;
        let y = t + (b - t) * 3 / 5;
        let notches = rng.range_u32(1, 1 + speed);
        for _ in 0..notches {
          win::wheel(w.hwnd, -120, x, y);
          std::thread::sleep(Duration::from_millis(rng.range_u32(30, 90) as u64));
        }
      }
      steps += 1;
      let base = match speed {
        1 => (900, 2200),
        2 => (500, 1400),
        _ => (250, 800),
      };
      let mut wait = rng.range_u32(base.0, base.1) as u64;
      if pauses && steps % rng.range_u32(6, 14).max(1) == 0 {
        wait += rng.range_u32(2000, 9000) as u64;
      }
      // Sleep in short slices so Esc and Stop answer quickly.
      let until = Instant::now() + Duration::from_millis(wait);
      while Instant::now() < until {
        if stop.load(Ordering::Relaxed) || win::esc_pressed() {
          break;
        }
        std::thread::sleep(Duration::from_millis(50));
      }
    }
    let mut s = SCROLL.lock().unwrap_or_else(|e| e.into_inner());
    if s
      .as_ref()
      .map(|(id, st)| id == &profile_id && std::sync::Arc::ptr_eq(st, &stop))
      .unwrap_or(false)
    {
      *s = None;
    }
    log::info!("Auto-scroll stopped profile={profile_id}");
  }

  fn repost_on(profile_id: &str) -> bool {
    let v = crate::multiface_repost::multiface_repost_get(profile_id.to_string());
    v.enabled()
  }
}

/// Starts following the profiles' windows (Windows only).
pub fn start(app: tauri::AppHandle) {
  #[cfg(windows)]
  {
    let _ = std::thread::Builder::new()
      .name("multiface-windows".into())
      .spawn(move || watch::run(app));
  }
  #[cfg(not(windows))]
  {
    let _ = app;
  }
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn upload_pages() {
    assert!(is_upload_page("Test – Channel content - YouTube Studio"));
    assert!(is_upload_page("Create reel | Meta Business Suite"));
    assert!(!is_upload_page("YouTube"));
    assert!(!is_upload_page("Facebook"));
  }
}
