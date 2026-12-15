//! Windows calls for MultiFace's window features: which window is in front,
//! its title and place, and each profile's own taskbar button (name in the
//! title, initials icon, separate taskbar group).
//!
//! Only the `windows` crate and std are used here, so the file can be
//! type-checked on its own.

#![cfg(windows)]

use std::collections::HashSet;
use windows::core::{PCWSTR, PWSTR};
use windows::Win32::Foundation::{HWND, LPARAM, RECT, WPARAM};
use windows::Win32::Storage::EnhancedStorage::{
  PKEY_AppUserModel_ID, PKEY_AppUserModel_RelaunchCommand,
  PKEY_AppUserModel_RelaunchDisplayNameResource, PKEY_AppUserModel_RelaunchIconResource,
};
use windows::Win32::System::Com::StructuredStorage::{
  PROPVARIANT, PROPVARIANT_0, PROPVARIANT_0_0, PROPVARIANT_0_0_0,
};
use windows::Win32::System::Com::{CoInitializeEx, COINIT_APARTMENTTHREADED};
use windows::Win32::System::Variant::VT_LPWSTR;
use windows::Win32::UI::Input::KeyboardAndMouse::{GetAsyncKeyState, VK_ESCAPE};
use windows::Win32::UI::Shell::PropertiesSystem::{IPropertyStore, SHGetPropertyStoreForWindow};
use windows::Win32::UI::WindowsAndMessaging::{
  CreateIconFromResourceEx, EnumWindows, GetForegroundWindow, GetWindow, GetWindowRect,
  GetWindowTextLengthW, GetWindowTextW, GetWindowThreadProcessId, IsWindowVisible, PostMessageW,
  SendMessageW, SetWindowTextW, GW_OWNER, HICON, ICON_BIG, ICON_SMALL, LR_DEFAULTCOLOR,
  WM_MOUSEWHEEL, WM_SETICON,
};

#[derive(Debug, Clone)]
pub struct Win {
  pub hwnd: isize,
  pub pid: u32,
  pub title: String,
  /// left, top, right, bottom in screen pixels.
  pub rect: (i32, i32, i32, i32),
}

fn h(hwnd: isize) -> HWND {
  HWND(hwnd as *mut core::ffi::c_void)
}

pub fn init_com() {
  unsafe {
    let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
  }
}

pub fn title_of(hwnd: isize) -> String {
  unsafe {
    let len = GetWindowTextLengthW(h(hwnd));
    if len <= 0 {
      return String::new();
    }
    let mut buf = vec![0u16; len as usize + 1];
    let n = GetWindowTextW(h(hwnd), &mut buf);
    String::from_utf16_lossy(&buf[..n.max(0) as usize])
  }
}

fn describe(hwnd: HWND) -> Option<Win> {
  if hwnd.0.is_null() {
    return None;
  }
  let mut pid = 0u32;
  let mut rect = RECT::default();
  unsafe {
    GetWindowThreadProcessId(hwnd, Some(&mut pid));
    let _ = GetWindowRect(hwnd, &mut rect);
  }
  Some(Win {
    hwnd: hwnd.0 as isize,
    pid,
    title: title_of(hwnd.0 as isize),
    rect: (rect.left, rect.top, rect.right, rect.bottom),
  })
}

pub fn foreground() -> Option<Win> {
  describe(unsafe { GetForegroundWindow() })
}

unsafe extern "system" fn collect(hwnd: HWND, lparam: LPARAM) -> windows::core::BOOL {
  let out = unsafe { &mut *(lparam.0 as *mut Vec<isize>) };
  let visible = unsafe { IsWindowVisible(hwnd) }.as_bool();
  let owned = unsafe { GetWindow(hwnd, GW_OWNER) }
    .map(|o| !o.0.is_null())
    .unwrap_or(false);
  if visible && !owned {
    out.push(hwnd.0 as isize);
  }
  windows::core::BOOL(1)
}

/// Visible top-level windows that belong to one of `pids`.
pub fn windows_of(pids: &HashSet<u32>) -> Vec<Win> {
  let mut all: Vec<isize> = Vec::new();
  unsafe {
    let _ = EnumWindows(Some(collect), LPARAM(&mut all as *mut Vec<isize> as isize));
  }
  all
    .into_iter()
    .filter_map(|w| describe(h(w)))
    .filter(|w| pids.contains(&w.pid))
    .collect()
}

pub fn set_title(hwnd: isize, title: &str) {
  let wide: Vec<u16> = title.encode_utf16().chain(std::iter::once(0)).collect();
  unsafe {
    let _ = SetWindowTextW(h(hwnd), PCWSTR(wide.as_ptr()));
  }
}

/// An icon from `multiface_core::icon::ico_image` bytes.
pub fn make_icon(image: &[u8], size: i32) -> Option<isize> {
  unsafe {
    CreateIconFromResourceEx(image, true, 0x0003_0000, size, size, LR_DEFAULTCOLOR)
      .ok()
      .map(|i| i.0 as isize)
  }
}

pub fn set_icons(hwnd: isize, small: isize, big: isize) {
  unsafe {
    SendMessageW(
      h(hwnd),
      WM_SETICON,
      Some(WPARAM(ICON_SMALL as usize)),
      Some(LPARAM(HICON(small as *mut core::ffi::c_void).0 as isize)),
    );
    SendMessageW(
      h(hwnd),
      WM_SETICON,
      Some(WPARAM(ICON_BIG as usize)),
      Some(LPARAM(HICON(big as *mut core::ffi::c_void).0 as isize)),
    );
  }
}

fn string_value(s: &[u16]) -> PROPVARIANT {
  PROPVARIANT {
    Anonymous: PROPVARIANT_0 {
      Anonymous: core::mem::ManuallyDrop::new(PROPVARIANT_0_0 {
        vt: VT_LPWSTR,
        wReserved1: 0,
        wReserved2: 0,
        wReserved3: 0,
        Anonymous: PROPVARIANT_0_0_0 {
          pwszVal: PWSTR(s.as_ptr() as *mut u16),
        },
      }),
    },
  }
}

/// Gives the window its own taskbar group: the profile's app id, with the
/// profile's name and icon for the button and jump list.
pub fn set_taskbar_identity(
  hwnd: isize,
  app_id: &str,
  name: &str,
  icon_path: &str,
  relaunch: &str,
) -> Result<(), String> {
  let wide = |s: &str| -> Vec<u16> { s.encode_utf16().chain(std::iter::once(0)).collect() };
  let id = wide(app_id);
  let name_w = wide(name);
  let icon = wide(&format!("{icon_path},0"));
  let cmd = wide(relaunch);
  unsafe {
    let store: IPropertyStore = SHGetPropertyStoreForWindow(h(hwnd)).map_err(|e| e.to_string())?;
    // The values point into the vectors above, which live until Commit.
    let set = |key, v: &[u16]| -> Result<(), String> {
      let pv = string_value(v);
      let r = store.SetValue(key, &pv).map_err(|e| e.to_string());
      core::mem::forget(pv);
      r
    };
    set(&PKEY_AppUserModel_ID, &id)?;
    set(&PKEY_AppUserModel_RelaunchCommand, &cmd)?;
    set(&PKEY_AppUserModel_RelaunchIconResource, &icon)?;
    set(&PKEY_AppUserModel_RelaunchDisplayNameResource, &name_w)?;
    store.Commit().map_err(|e| e.to_string())?;
  }
  Ok(())
}

/// A mouse-wheel turn at screen point (x, y), sent to the window the way the
/// mouse sends it. Negative `delta` scrolls down (120 = one notch).
pub fn wheel(hwnd: isize, delta: i16, x: i32, y: i32) {
  let wparam = ((delta as u16 as u32) << 16) as usize;
  let lparam = (((y as u16 as u32) << 16) | (x as u16 as u32)) as isize;
  unsafe {
    let _ = PostMessageW(Some(h(hwnd)), WM_MOUSEWHEEL, WPARAM(wparam), LPARAM(lparam));
  }
}

/// Whether Esc is held down right now.
pub fn esc_pressed() -> bool {
  (unsafe { GetAsyncKeyState(VK_ESCAPE.0 as i32) } as u16) & 0x8000 != 0
}
