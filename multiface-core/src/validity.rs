//! The Validity Checker: does this fingerprint look like one real device
//! sitting behind this proxy?
//!
//! It reads the fingerprint exactly as Wayfern stores it (the
//! `WayfernFingerprintConfig` JSON) and returns one [`Check`] per rule, each
//! `ok`, `info`, `warn` or `fail`, plus a 0–100 score. Nothing here changes
//! the fingerprint; [`crate::unique`] does that.
//!
//! The rules come from how real Chrome on real Windows behaves, for example:
//!
//! - `navigator.deviceMemory` is never above 8, whatever RAM the PC has.
//! - The Windows 11 taskbar is 48 px tall at 100% scaling (Windows 10: 40 px),
//!   so `screen.availHeight` on a 1080p Windows 11 screen is 1032, not 1040.
//! - Windows Chrome draws WebGL through ANGLE on Direct3D 11, and canvas is
//!   drawn by the real card, so the claimed GPU vendor must be one this PC has.
//! - Location data (timezone, language, GPS) must agree with the proxy's
//!   exit IP, and GPS must not be a rounded city-centre point.

use crate::geo::{decimal_places, distance_km};
use crate::host::{parse_angle_renderer, GpuVendor};
use crate::proxy::ProxyScheme;
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Level {
  Ok,
  Info,
  Warn,
  Fail,
}

#[derive(Debug, Clone, Serialize)]
pub struct Check {
  /// Stable id, used by the UI for translations and "fix" buttons.
  pub id: &'static str,
  pub level: Level,
  pub title: String,
  pub detail: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct Report {
  pub score: u8,
  pub worst: Level,
  pub checks: Vec<Check>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum HostOs {
  Windows,
  Macos,
  Linux,
}

/// Where the proxy really comes out, from the proxy check.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ExitInfo {
  pub ip: Option<String>,
  /// ISO 3166 alpha-2, like `US`.
  pub country_code: Option<String>,
  pub city: Option<String>,
  pub timezone: Option<String>,
  pub latitude: Option<f64>,
  pub longitude: Option<f64>,
}

/// Which country the DNS resolvers a leak test saw belong to.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DnsLeakResult {
  pub resolver_countries: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CheckContext {
  pub host_os: HostOs,
  /// Real GPU vendors of this PC. Empty when they could not be read.
  #[serde(default)]
  pub host_gpu_vendors: Vec<GpuVendor>,
  #[serde(default)]
  pub exit: Option<ExitInfo>,
  #[serde(default)]
  pub proxy_scheme: Option<ProxyScheme>,
  /// `auto`, `tcp_only` or `block`, as Donut stores it.
  #[serde(default)]
  pub webrtc_mode: Option<String>,
  #[serde(default)]
  pub dns_leak: Option<DnsLeakResult>,
  /// Whether this profile is meant to be a touch-screen device.
  #[serde(default)]
  pub touch_device: bool,
  /// The browser draws canvas and WebGL on the CPU (SwiftShader), as
  /// Wayfern does, so the real graphics card never shows in its images.
  #[serde(default)]
  pub software_rendering: bool,
}

/// Real Chrome reports one of these, rounded down.
const DEVICE_MEMORY_VALUES: [f64; 6] = [0.25, 0.5, 1.0, 2.0, 4.0, 8.0];

/// CSS-pixel screen sizes common on real desktops and laptops (at the
/// scaling Windows applies, so 1536×864 is a 1080p laptop at 125%).
const COMMON_SCREENS: [(u32, u32); 22] = [
  (1280, 720),
  (1280, 800),
  (1280, 1024),
  (1360, 768),
  (1366, 768),
  (1440, 900),
  (1440, 960),
  (1536, 864),
  (1600, 900),
  (1680, 1050),
  (1707, 960),
  (1745, 982),
  (1920, 1080),
  (1920, 1200),
  (2048, 1152),
  (2560, 1080),
  (2560, 1440),
  (2560, 1600),
  (2880, 1620),
  (3440, 1440),
  (3840, 1600),
  (3840, 2160),
];

const WINDOWS_SCALES: [f64; 6] = [1.0, 1.25, 1.5, 1.75, 2.0, 2.25];

fn s<'a>(fp: &'a Value, key: &str) -> Option<&'a str> {
  fp.get(key)
    .and_then(Value::as_str)
    .filter(|v| !v.is_empty())
}

fn n(fp: &Value, key: &str) -> Option<f64> {
  fp.get(key).and_then(|v| {
    v.as_f64()
      .or_else(|| v.as_str().and_then(|s| s.parse().ok()))
  })
}

fn b(fp: &Value, key: &str) -> Option<bool> {
  fp.get(key).and_then(Value::as_bool)
}

/// The OS a user agent string claims.
fn ua_os(ua: &str) -> Option<HostOs> {
  if ua.contains("Windows NT") {
    Some(HostOs::Windows)
  } else if ua.contains("Macintosh") || ua.contains("Mac OS X") {
    Some(HostOs::Macos)
  } else if ua.contains("X11") || ua.contains("Linux x86_64") {
    Some(HostOs::Linux)
  } else {
    None
  }
}

fn platform_os(platform: &str) -> Option<HostOs> {
  match platform {
    "Win32" | "Windows" => Some(HostOs::Windows),
    "MacIntel" | "macOS" => Some(HostOs::Macos),
    p if p.starts_with("Linux") => Some(HostOs::Linux),
    _ => None,
  }
}

fn os_name(os: HostOs) -> &'static str {
  match os {
    HostOs::Windows => "Windows",
    HostOs::Macos => "macOS",
    HostOs::Linux => "Linux",
  }
}

/// `Chrome/142.0.0.0` → `(142, true)`; the flag says the rest is zeros, as
/// Chrome's reduced user agent always sends.
fn ua_chrome_version(ua: &str) -> Option<(u32, bool)> {
  let rest = &ua[ua.find("Chrome/")? + 7..];
  let ver: String = rest
    .chars()
    .take_while(|c| c.is_ascii_digit() || *c == '.')
    .collect();
  let mut parts = ver.split('.');
  let major = parts.next()?.parse().ok()?;
  let reduced = parts.all(|p| p == "0");
  Some((major, reduced))
}

struct Builder {
  checks: Vec<Check>,
}

impl Builder {
  fn push(
    &mut self,
    id: &'static str,
    level: Level,
    title: impl Into<String>,
    detail: impl Into<String>,
  ) {
    self.checks.push(Check {
      id,
      level,
      title: title.into(),
      detail: detail.into(),
    });
  }
}

pub fn check(fp: &Value, ctx: &CheckContext) -> Report {
  let mut r = Builder { checks: Vec::new() };
  let is_windows_fp = s(fp, "userAgent").and_then(ua_os) == Some(HostOs::Windows);

  check_os(fp, ctx, &mut r);
  check_browser_version(fp, &mut r);
  check_hardware(fp, &mut r);
  check_screen(fp, is_windows_fp, &mut r);
  check_gpu(fp, ctx, is_windows_fp, &mut r);
  check_location(fp, ctx, &mut r);
  check_network(ctx, &mut r);
  check_small_tells(fp, ctx, &mut r);

  let mut score: i32 = 100;
  for c in &r.checks {
    score -= match c.level {
      Level::Fail => 15,
      Level::Warn => 5,
      _ => 0,
    };
  }
  let worst = r.checks.iter().map(|c| c.level).max().unwrap_or(Level::Ok);
  Report {
    score: score.clamp(0, 100) as u8,
    worst,
    checks: r.checks,
  }
}

fn check_os(fp: &Value, ctx: &CheckContext, r: &mut Builder) {
  let ua = s(fp, "userAgent").unwrap_or_default();
  let claimed = ua_os(ua);
  let platform = s(fp, "platform").and_then(platform_os);
  match (claimed, platform) {
    (Some(a), Some(b)) if a == b => r.push(
      "os.agree",
      Level::Ok,
      format!("User agent and platform both say {}", os_name(a)),
      "",
    ),
    (Some(a), Some(b)) => r.push(
      "os.agree",
      Level::Fail,
      "User agent and platform disagree",
      format!(
        "The user agent says {} but navigator.platform says {}.",
        os_name(a),
        os_name(b)
      ),
    ),
    _ => r.push(
      "os.agree",
      Level::Warn,
      "OS could not be read from the user agent or platform",
      "Fill in both, or let the browser generate them.",
    ),
  }
  if let Some(os) = claimed {
    if os != ctx.host_os {
      r.push(
        "os.host",
        Level::Warn,
        format!("{} fingerprint on a {} computer", os_name(os), os_name(ctx.host_os)),
        "Fonts and text drawing come from the real OS, so a different OS is easier to spot. Use the same OS as this PC.",
      );
    } else {
      r.push("os.host", Level::Ok, "Same OS as this computer", "");
    }
  }

  if claimed == Some(HostOs::Windows) {
    if let Some(pv) = s(fp, "platformVersion") {
      let major: Option<u32> = pv.split('.').next().and_then(|m| m.parse().ok());
      match major {
        Some(1..=10) => r.push(
          "os.version",
          Level::Ok,
          format!("Windows 10 (platformVersion {pv})"),
          "",
        ),
        Some(13..=15) => r.push(
          "os.version",
          Level::Ok,
          format!("Windows 11 (platformVersion {pv})"),
          "",
        ),
        Some(m) if m > 15 => r.push(
          "os.version",
          Level::Info,
          format!("platformVersion {pv} is newer than Windows 11 24H2"),
          "Fine if it matches a Windows release that is out now.",
        ),
        _ => r.push(
          "os.version",
          Level::Fail,
          format!("platformVersion {pv} is not a real Windows version"),
          "Windows 10 reports 1.0.0 to 10.0.0 and Windows 11 reports 13.0.0 or higher.",
        ),
      }
    }
  }
}

fn check_browser_version(fp: &Value, r: &mut Builder) {
  let Some((major, reduced)) = s(fp, "userAgent").and_then(ua_chrome_version) else {
    return;
  };
  if !reduced {
    r.push(
      "browser.reduced_ua",
      Level::Warn,
      "User agent shows the full Chrome build number",
      format!(
        "Real Chrome sends Chrome/{major}.0.0.0; the full build only appears in client hints."
      ),
    );
  }
  if let Some(bv) = s(fp, "brandVersion") {
    let brand_major: Option<u32> = bv.split('.').next().and_then(|m| m.parse().ok());
    if brand_major != Some(major) {
      r.push(
        "browser.brand",
        Level::Fail,
        "Client hints and user agent show different Chrome versions",
        format!("User agent: {major}, client hints: {bv}."),
      );
    } else {
      r.push(
        "browser.brand",
        Level::Ok,
        format!("Chrome {major} everywhere"),
        "",
      );
    }
  }
}

fn check_hardware(fp: &Value, r: &mut Builder) {
  if let Some(mem) = n(fp, "deviceMemory") {
    if mem > 8.0 {
      r.push(
        "hw.memory",
        Level::Fail,
        format!("deviceMemory is {mem}"),
        "Chrome never reports more than 8, even on a 32 GB PC. Use 8.",
      );
    } else if !DEVICE_MEMORY_VALUES.iter().any(|v| (v - mem).abs() < 1e-9) {
      r.push(
        "hw.memory",
        Level::Fail,
        format!("deviceMemory {mem} is not a value Chrome reports"),
        "Chrome only reports 0.25, 0.5, 1, 2, 4 or 8.",
      );
    } else if mem < 4.0 {
      r.push(
        "hw.memory",
        Level::Info,
        format!("deviceMemory {mem}: a low-end PC"),
        "Real, but rare for a PC that edits and uploads video.",
      );
    } else {
      r.push("hw.memory", Level::Ok, format!("deviceMemory {mem}"), "");
    }
  }

  if let Some(cores) = n(fp, "hardwareConcurrency") {
    let c = cores as u32;
    let level = if !(2..=64).contains(&c) {
      Level::Fail
    } else if c % 2 == 1 || c > 32 {
      Level::Warn
    } else {
      Level::Ok
    };
    r.push(
      "hw.cores",
      level,
      format!("{c} CPU threads"),
      match level {
        Level::Ok => "",
        Level::Warn => "Odd or very high thread counts are rare on desktop CPUs.",
        _ => "No real desktop reports this.",
      },
    );
    if let Some(mem) = n(fp, "deviceMemory") {
      if c >= 12 && mem < 4.0 {
        r.push(
          "hw.balance",
          Level::Warn,
          format!("{c} threads with deviceMemory {mem}"),
          "A CPU this strong almost never ships with under 4 GB of RAM.",
        );
      }
    }
  }
}

fn check_screen(fp: &Value, is_windows_fp: bool, r: &mut Builder) {
  let (Some(w), Some(h)) = (n(fp, "screenWidth"), n(fp, "screenHeight")) else {
    return;
  };
  let (w, h) = (w as u32, h as u32);
  if COMMON_SCREENS.contains(&(w, h)) {
    r.push("screen.size", Level::Ok, format!("Screen {w} × {h}"), "");
  } else {
    r.push(
      "screen.size",
      Level::Warn,
      format!("Screen {w} × {h} is an unusual size"),
      "Pick a common monitor size such as 1920 × 1080 or 1536 × 864.",
    );
  }

  let dpr = n(fp, "devicePixelRatio").unwrap_or(1.0);
  if is_windows_fp && !WINDOWS_SCALES.iter().any(|v| (v - dpr).abs() < 0.001) {
    r.push(
      "screen.scale",
      Level::Fail,
      format!("devicePixelRatio {dpr} is not a Windows scaling step"),
      "Windows uses 100%, 125%, 150%, 175%, 200% or 225%.",
    );
  }

  let (aw, ah) = (
    n(fp, "screenAvailWidth").map(|v| v as u32).unwrap_or(w),
    n(fp, "screenAvailHeight").map(|v| v as u32).unwrap_or(h),
  );
  if aw > w || ah > h {
    r.push(
      "screen.avail",
      Level::Fail,
      "Available screen area is bigger than the screen",
      format!("{aw} × {ah} inside {w} × {h}."),
    );
    return;
  }
  if !is_windows_fp {
    return;
  }
  // The taskbar takes its height in physical pixels; CSS pixels divide by
  // the scale. Bottom or top taskbar takes height, a side one takes width.
  let win11 = s(fp, "platformVersion")
    .and_then(|v| v.split('.').next()?.parse::<u32>().ok())
    .is_some_and(|m| m >= 13);
  let bar_px = if win11 { 48.0 } else { 40.0 };
  let expected = (bar_px / dpr).round() as i64;
  let taken = (h - ah) as i64;
  let side = (w - aw) as i64;
  let ok = taken == 0 && side == 0 // auto-hidden taskbar
    || (taken - expected).abs() <= 1 && side == 0
    || side > 0 && taken == 0;
  if ok {
    r.push("screen.taskbar", Level::Ok, "Taskbar space looks real", "");
  } else {
    let real_h = h as i64 - expected;
    r.push(
      "screen.taskbar",
      Level::Warn,
      format!("availHeight {ah} does not fit a {} taskbar", if win11 { "Windows 11" } else { "Windows 10" }),
      format!(
        "The {} taskbar is {bar_px} px at 100% scaling, so at this scale availHeight should be {real_h}.",
        if win11 { "Windows 11" } else { "Windows 10" }
      ),
    );
  }
}

fn check_gpu(fp: &Value, ctx: &CheckContext, is_windows_fp: bool, r: &mut Builder) {
  let Some(renderer) = s(fp, "webglRenderer") else {
    r.push(
      "gpu.present",
      Level::Warn,
      "No WebGL renderer set",
      "The browser will show its real one. Let Make Unique or the browser fill it.",
    );
    return;
  };
  let parsed = parse_angle_renderer(renderer);
  if is_windows_fp {
    match &parsed {
      Some(a) if a.backend.contains("D3D11") => r.push(
        "gpu.backend",
        Level::Ok,
        "WebGL runs on Direct3D 11, as on real Windows Chrome",
        "",
      ),
      Some(a) => r.push(
        "gpu.backend",
        Level::Warn,
        format!("WebGL backend {} is unusual on Windows", a.backend),
        "Windows Chrome draws through ANGLE on Direct3D 11.",
      ),
      None => r.push(
        "gpu.backend",
        Level::Fail,
        "WebGL renderer is not in the ANGLE form Windows Chrome uses",
        "Expected: ANGLE (Vendor, Model (0x....) Direct3D11 vs_5_0 ps_5_0, D3D11).",
      ),
    }
  }

  let vendor = parsed
    .as_ref()
    .map(|a| a.vendor)
    .unwrap_or_else(|| GpuVendor::from_name(renderer));
  if let Some(webgl_vendor) = s(fp, "webglVendor") {
    let vendor_says = GpuVendor::from_name(webgl_vendor);
    // `Google Inc. (NVIDIA)` names the card maker in brackets; plain
    // `WebKit`-style vendors name none and are left alone.
    if vendor_says != GpuVendor::Other && vendor_says != vendor {
      r.push(
        "gpu.vendor_pair",
        Level::Fail,
        "WebGL vendor and renderer name different GPU makers",
        format!("Vendor: {webgl_vendor}, renderer: {renderer}."),
      );
    }
  }

  if ctx.software_rendering {
    r.push(
      "gpu.host",
      Level::Ok,
      "Drawing runs on the CPU, so the real GPU never shows",
      "This browser renders canvas and WebGL in software, so any GPU maker in the fingerprint is consistent with its images.",
    );
  } else if ctx.host_gpu_vendors.is_empty() {
    r.push(
      "gpu.host",
      Level::Info,
      "This PC's real GPU could not be read",
      "MultiFace could not compare the fingerprint's GPU with the real card.",
    );
  } else if ctx.host_gpu_vendors.contains(&vendor) {
    r.push(
      "gpu.host",
      Level::Ok,
      format!("{} GPU, same maker as this PC's card", vendor.label()),
      "",
    );
  } else {
    let real: Vec<_> = ctx.host_gpu_vendors.iter().map(|v| v.label()).collect();
    r.push(
      "gpu.host",
      Level::Warn,
      format!("Fingerprint says {} but this PC has {}", vendor.label(), real.join(" and ")),
      "Canvas and WebGL images are drawn by the real card, so rendering tests can tell. Press Make unique again for a GPU from the same maker.",
    );
  }

  if let (Some(a), Some(cores)) = (&parsed, n(fp, "hardwareConcurrency")) {
    let m = a.model.to_ascii_lowercase();
    let high_end = [
      "rtx 30", "rtx 40", "rtx 50", "rx 6", "rx 7", "rx 9", "arc a7", "arc b5",
    ]
    .iter()
    .any(|k| m.contains(k));
    if high_end && cores <= 4.0 {
      r.push(
        "gpu.balance",
        Level::Warn,
        format!("{} with only {cores} CPU threads", a.model),
        "A modern gaming card is almost always paired with a 6-core or bigger CPU.",
      );
    }
  }
}

fn check_location(fp: &Value, ctx: &CheckContext, r: &mut Builder) {
  let Some(exit) = &ctx.exit else {
    r.push(
      "geo.exit",
      Level::Info,
      "Proxy not checked yet",
      "Press Check proxy so timezone, language and GPS can be compared with the exit IP.",
    );
    return;
  };

  match (s(fp, "timezone"), exit.timezone.as_deref()) {
    (Some(tz), Some(exit_tz)) if tz == exit_tz => r.push(
      "geo.timezone",
      Level::Ok,
      format!("Timezone {tz} matches the proxy IP"),
      "",
    ),
    (Some(tz), Some(exit_tz)) => r.push(
      "geo.timezone",
      Level::Fail,
      format!("Timezone {tz} but the proxy IP is in {exit_tz}"),
      "This is one of the first things sites compare.",
    ),
    (None, _) => r.push(
      "geo.timezone",
      Level::Warn,
      "No timezone set",
      "The real timezone of this PC will show.",
    ),
    _ => {}
  }

  if let (Some(lang), Some(cc)) = (s(fp, "language"), exit.country_code.as_deref()) {
    let region = lang.split(['-', '_']).nth(1).map(str::to_ascii_uppercase);
    match region.as_deref() {
      Some(rg) if rg.eq_ignore_ascii_case(cc) => r.push(
        "geo.language",
        Level::Ok,
        format!("Language {lang} fits {cc}"),
        "",
      ),
      Some("US") => r.push(
        "geo.language",
        Level::Info,
        format!("Language {lang} with a {cc} IP"),
        "Common worldwide, but the local language is a closer match.",
      ),
      Some(rg) => r.push(
        "geo.language",
        Level::Warn,
        format!("Language {lang} is for {rg}, the IP is in {cc}"),
        "Use the language of the proxy's country.",
      ),
      None => r.push("geo.language", Level::Ok, format!("Language {lang}"), ""),
    }
  }

  let (Some(lat), Some(lon)) = (n(fp, "latitude"), n(fp, "longitude")) else {
    return;
  };
  if let (Some(elat), Some(elon)) = (exit.latitude, exit.longitude) {
    let d = distance_km(lat, lon, elat, elon);
    if d > 60.0 {
      r.push(
        "geo.distance",
        Level::Fail,
        format!("GPS point is {d:.0} km from the proxy's city"),
        "Move it near the IP's city, or press Make unique.",
      );
    } else if d < 0.5 {
      r.push(
        "geo.distance",
        Level::Warn,
        "GPS point is the exact city centre the IP database gives",
        "Real devices are in homes around the city, not on its centre point. Press Make unique.",
      );
    } else {
      r.push(
        "geo.distance",
        Level::Ok,
        format!("GPS is {d:.1} km from the IP's city centre"),
        "",
      );
    }
  }
  let places = decimal_places(lat).min(decimal_places(lon));
  if places < 5 {
    r.push(
      "geo.precision",
      Level::Warn,
      format!("GPS has only {places} decimal places"),
      "Real positions carry 6 or more. Rounded numbers look typed in.",
    );
  }
  if let Some(acc) = n(fp, "accuracy") {
    if !(100.0..=5000.0).contains(&acc) {
      r.push(
        "geo.accuracy",
        Level::Warn,
        format!("Location accuracy {acc} m"),
        "A desktop without GPS gets Wi-Fi or IP based positions, usually 500 to 2000 m.",
      );
    } else {
      r.push(
        "geo.accuracy",
        Level::Ok,
        format!("Location accuracy {acc} m"),
        "",
      );
    }
  }
}

fn check_network(ctx: &CheckContext, r: &mut Builder) {
  if let Some(scheme) = ctx.proxy_scheme {
    if !scheme.carries_udp() {
      let webrtc = ctx.webrtc_mode.as_deref().unwrap_or("auto");
      let level = if webrtc == "auto" {
        Level::Warn
      } else {
        Level::Info
      };
      r.push(
        "net.udp",
        level,
        format!("{} proxy carries no UDP", scheme.as_str().to_ascii_uppercase()),
        if webrtc == "auto" {
          "Set WebRTC to TCP only, or use a SOCKS5 proxy, so WebRTC cannot go around the proxy."
        } else {
          "WebRTC is limited, so nothing leaks. SOCKS5 is still the closer match to a home connection."
        },
      );
    } else {
      r.push(
        "net.udp",
        Level::Ok,
        "SOCKS5 proxy, UDP goes through it",
        "",
      );
    }
  }
  if let (Some(dns), Some(cc)) = (
    &ctx.dns_leak,
    ctx.exit.as_ref().and_then(|e| e.country_code.as_deref()),
  ) {
    let foreign: Vec<_> = dns
      .resolver_countries
      .iter()
      .filter(|c| !c.eq_ignore_ascii_case(cc))
      .cloned()
      .collect();
    if foreign.is_empty() {
      r.push(
        "net.dns",
        Level::Ok,
        format!("DNS resolvers are in {cc}"),
        "",
      );
    } else {
      r.push(
        "net.dns",
        Level::Fail,
        format!("DNS leak: resolvers in {}", foreign.join(", ")),
        "Your real ISP's country shows. Turn on remote DNS for this proxy.",
      );
    }
  }
}

fn check_small_tells(fp: &Value, ctx: &CheckContext, r: &mut Builder) {
  match s(fp, "canvasNoiseSeed") {
    Some(_) => r.push("canvas.seed", Level::Ok, "Canvas has its own seed", ""),
    None => r.push(
      "canvas.seed",
      Level::Fail,
      "No canvas seed",
      "Every profile on this PC would draw the same canvas and look like one device. Press Make unique.",
    ),
  }
  if b(fp, "webdriver") == Some(true) {
    r.push(
      "tell.webdriver",
      Level::Fail,
      "navigator.webdriver is true",
      "This is the first thing bot checks read.",
    );
  }
  if let Some(touch) = n(fp, "maxTouchPoints") {
    if touch > 0.0 && !ctx.touch_device {
      r.push(
        "tell.touch",
        Level::Info,
        format!("{touch} touch points"),
        "Fine for a touch-screen laptop; a desktop PC reports 0.",
      );
    }
  }
  if let Some(rate) = n(fp, "audioSampleRate") {
    if rate != 44100.0 && rate != 48000.0 {
      r.push(
        "tell.audio",
        Level::Warn,
        format!("Audio sample rate {rate}"),
        "Windows sound cards run at 44100 or 48000.",
      );
    }
  }
  if let Some(depth) = n(fp, "screenColorDepth") {
    if depth != 24.0 && depth != 30.0 {
      r.push(
        "tell.color",
        Level::Warn,
        format!("Colour depth {depth}"),
        "Real screens report 24, or 30 with HDR.",
      );
    }
  }
}

#[cfg(test)]
mod tests {
  use super::*;
  use serde_json::json;

  fn good_fp() -> Value {
    json!({
      "userAgent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36",
      "platform": "Win32",
      "platformVersion": "15.0.0",
      "brandVersion": "142.0.7444.60",
      "hardwareConcurrency": 12,
      "deviceMemory": 8,
      "screenWidth": 1920, "screenHeight": 1080,
      "screenAvailWidth": 1920, "screenAvailHeight": 1032,
      "screenColorDepth": 24,
      "devicePixelRatio": 1,
      "webglVendor": "Google Inc. (NVIDIA)",
      "webglRenderer": "ANGLE (NVIDIA, NVIDIA GeForce GTX 1660 SUPER (0x000021C4) Direct3D11 vs_5_0 ps_5_0, D3D11)",
      "timezone": "America/Chicago",
      "language": "en-US",
      "latitude": 32.861437, "longitude": -96.733512, "accuracy": 1137,
      "canvasNoiseSeed": "9c1f4e7a20b3d8f6",
      "maxTouchPoints": 0,
      "audioSampleRate": 48000,
      "webdriver": false
    })
  }

  fn ctx() -> CheckContext {
    CheckContext {
      host_os: HostOs::Windows,
      host_gpu_vendors: vec![GpuVendor::Nvidia],
      exit: Some(ExitInfo {
        ip: Some("203.0.113.7".into()),
        country_code: Some("US".into()),
        city: Some("Dallas".into()),
        timezone: Some("America/Chicago".into()),
        latitude: Some(32.7767),
        longitude: Some(-96.7970),
      }),
      proxy_scheme: Some(ProxyScheme::Socks5),
      webrtc_mode: None,
      dns_leak: Some(DnsLeakResult {
        resolver_countries: vec!["US".into()],
      }),
      touch_device: false,
      software_rendering: false,
    }
  }

  fn level_of(report: &Report, id: &str) -> Level {
    report
      .checks
      .iter()
      .find(|c| c.id == id)
      .map(|c| c.level)
      .unwrap_or_else(|| panic!("no check {id}"))
  }

  #[test]
  fn a_clean_profile_scores_100() {
    let report = check(&good_fp(), &ctx());
    let bad: Vec<_> = report
      .checks
      .iter()
      .filter(|c| c.level >= Level::Warn)
      .collect();
    assert!(bad.is_empty(), "{bad:#?}");
    assert_eq!(report.score, 100);
  }

  #[test]
  fn device_memory_above_8_fails() {
    let mut fp = good_fp();
    fp["deviceMemory"] = json!(16);
    assert_eq!(level_of(&check(&fp, &ctx()), "hw.memory"), Level::Fail);
    fp["deviceMemory"] = json!(6);
    assert_eq!(level_of(&check(&fp, &ctx()), "hw.memory"), Level::Fail);
  }

  #[test]
  fn windows_10_taskbar_height_on_windows_11_is_caught() {
    // 1040 is a Windows 10 taskbar (40 px); Windows 11 takes 48 px.
    let mut fp = good_fp();
    fp["screenAvailHeight"] = json!(1040);
    let report = check(&fp, &ctx());
    assert_eq!(level_of(&report, "screen.taskbar"), Level::Warn);
    fp["platformVersion"] = json!("10.0.0");
    assert_eq!(level_of(&check(&fp, &ctx()), "screen.taskbar"), Level::Ok);
  }

  #[test]
  fn scaled_laptop_taskbar_is_fine() {
    let mut fp = good_fp();
    fp["screenWidth"] = json!(1536);
    fp["screenHeight"] = json!(864);
    fp["screenAvailWidth"] = json!(1536);
    fp["screenAvailHeight"] = json!(826); // 864 - 48/1.25
    fp["devicePixelRatio"] = json!(1.25);
    assert_eq!(level_of(&check(&fp, &ctx()), "screen.taskbar"), Level::Ok);
  }

  #[test]
  fn gpu_maker_must_be_on_this_pc() {
    let mut c = ctx();
    c.host_gpu_vendors = vec![GpuVendor::Amd];
    assert_eq!(level_of(&check(&good_fp(), &c), "gpu.host"), Level::Warn);
  }

  #[test]
  fn software_rendering_skips_the_gpu_maker_rule() {
    let mut c = ctx();
    c.host_gpu_vendors = vec![GpuVendor::Amd];
    c.software_rendering = true;
    assert_eq!(level_of(&check(&good_fp(), &c), "gpu.host"), Level::Ok);
  }

  #[test]
  fn opengl_renderer_on_windows_is_caught() {
    let mut fp = good_fp();
    fp["webglRenderer"] = json!("ANGLE (NVIDIA, NVIDIA GeForce GTX 1660 SUPER, OpenGL 4.5)");
    assert_eq!(level_of(&check(&fp, &ctx()), "gpu.backend"), Level::Warn);
    fp["webglRenderer"] = json!("NVIDIA GeForce GTX 1660 SUPER");
    assert_eq!(level_of(&check(&fp, &ctx()), "gpu.backend"), Level::Fail);
  }

  #[test]
  fn vendor_and_renderer_must_agree() {
    let mut fp = good_fp();
    fp["webglVendor"] = json!("Google Inc. (Intel)");
    assert_eq!(
      level_of(&check(&fp, &ctx()), "gpu.vendor_pair"),
      Level::Fail
    );
  }

  #[test]
  fn city_centre_and_rounded_gps_are_flagged() {
    let mut fp = good_fp();
    fp["latitude"] = json!(32.7767);
    fp["longitude"] = json!(-96.797);
    fp["accuracy"] = json!(80);
    let report = check(&fp, &ctx());
    assert_eq!(level_of(&report, "geo.distance"), Level::Warn);
    assert_eq!(level_of(&report, "geo.precision"), Level::Warn);
    assert_eq!(level_of(&report, "geo.accuracy"), Level::Warn);
  }

  #[test]
  fn timezone_must_match_exit() {
    let mut fp = good_fp();
    fp["timezone"] = json!("Asia/Karachi");
    assert_eq!(level_of(&check(&fp, &ctx()), "geo.timezone"), Level::Fail);
  }

  #[test]
  fn http_proxy_with_auto_webrtc_warns() {
    let mut c = ctx();
    c.proxy_scheme = Some(ProxyScheme::Http);
    assert_eq!(level_of(&check(&good_fp(), &c), "net.udp"), Level::Warn);
    c.webrtc_mode = Some("tcp_only".into());
    assert_eq!(level_of(&check(&good_fp(), &c), "net.udp"), Level::Info);
  }

  #[test]
  fn dns_leak_fails() {
    let mut c = ctx();
    c.dns_leak = Some(DnsLeakResult {
      resolver_countries: vec!["US".into(), "PK".into()],
    });
    assert_eq!(level_of(&check(&good_fp(), &c), "net.dns"), Level::Fail);
  }

  #[test]
  fn missing_canvas_seed_fails_and_costs_score() {
    let mut fp = good_fp();
    fp.as_object_mut().unwrap().remove("canvasNoiseSeed");
    let report = check(&fp, &ctx());
    assert_eq!(level_of(&report, "canvas.seed"), Level::Fail);
    assert_eq!(report.score, 85);
    assert_eq!(report.worst, Level::Fail);
  }

  #[test]
  fn ua_and_platform_disagreeing_fails() {
    let mut fp = good_fp();
    fp["platform"] = json!("MacIntel");
    assert_eq!(level_of(&check(&fp, &ctx()), "os.agree"), Level::Fail);
  }

  #[test]
  fn fake_windows_versions_fail() {
    let mut fp = good_fp();
    fp["platformVersion"] = json!("11.0.0");
    assert_eq!(level_of(&check(&fp, &ctx()), "os.version"), Level::Fail);
  }

  #[test]
  fn chrome_versions_must_match() {
    let mut fp = good_fp();
    fp["brandVersion"] = json!("139.0.0.0");
    assert_eq!(level_of(&check(&fp, &ctx()), "browser.brand"), Level::Fail);
  }
}
