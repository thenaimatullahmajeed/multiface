//! Each running profile gets its own taskbar button on Windows: a separate
//! taskbar group with the profile's initials icon and its name in the jump
//! list. Set once per browser window, with calls that can't wait on a busy
//! window; the window title is left to the browser.

#[cfg(windows)]
mod watch {
  use crate::multiface_win as win;
  use multiface_core::icon;
  use std::collections::{HashMap, HashSet};
  use std::time::Duration;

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

  pub fn run() {
    win::init_com();
    let exe = std::env::current_exe()
      .map(|p| p.to_string_lossy().into_owned())
      .unwrap_or_default();
    let mut done: HashSet<isize> = HashSet::new();
    let mut icons: HashMap<String, (isize, isize, String)> = HashMap::new();
    loop {
      std::thread::sleep(Duration::from_secs(3));
      let map = running_profiles();
      if map.is_empty() {
        done.clear();
        continue;
      }
      let pids: HashSet<u32> = map.keys().copied().collect();
      for w in win::windows_of(&pids) {
        if done.contains(&w.hwnd) {
          continue;
        }
        let Some(r) = map.get(&w.pid) else { continue };
        let key = format!("{}:{}", r.id, r.name);
        if !icons.contains_key(&key) {
          let ini = icon::initials(&r.name);
          let bg = icon::colour_for(&r.id);
          let small = win::make_icon(&icon::ico_image(&icon::draw(&ini, bg, 16), 16), 16);
          let big = win::make_icon(&icon::ico_image(&icon::draw(&ini, bg, 32), 32), 32);
          let dir = crate::app_dirs::data_dir().join("multiface-icons");
          let _ = std::fs::create_dir_all(&dir);
          let path = dir.join(format!("{}.ico", r.id));
          let _ = std::fs::write(&path, icon::ico_file(&ini, bg, &[16, 32, 48, 256]));
          match (small, big) {
            (Some(s), Some(b)) => {
              icons.insert(key.clone(), (s, b, path.to_string_lossy().into_owned()));
            }
            _ => continue,
          }
        }
        let Some((small, big, path)) = icons.get(&key).cloned() else {
          continue;
        };
        done.insert(w.hwnd);
        let app_id = format!("MultiFace.Profile.{}", r.id);
        if let Err(e) = win::set_taskbar_identity(w.hwnd, &app_id, &r.name, &path, &exe) {
          log::debug!("Taskbar identity not set err=\"{e}\"");
        }
        win::set_icons(w.hwnd, small, big);
      }
    }
  }
}

/// Starts giving running profiles their own taskbar buttons (Windows only).
pub fn start() {
  #[cfg(windows)]
  {
    let _ = std::thread::Builder::new()
      .name("multiface-taskbar".into())
      .spawn(watch::run);
  }
}
