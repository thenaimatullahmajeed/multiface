//! What this computer really is.
//!
//! The browser draws canvas and WebGL with the real graphics card, whatever
//! the fingerprint claims. A profile that says "NVIDIA" while an AMD card does
//! the drawing can be caught by rendering tests, so MultiFace learns the real
//! vendors once and keeps every profile's GPU inside them.
//!
//! On Windows the app reads them with:
//!
//! ```text
//! powershell -NoProfile -Command "Get-CimInstance Win32_VideoController |
//!   Select-Object Name,PNPDeviceID | ConvertTo-Json -Compress"
//! ```
//!
//! and hands the output to [`parse_windows_video_controllers`].

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum GpuVendor {
  Nvidia,
  Amd,
  Intel,
  Other,
}

impl GpuVendor {
  /// From a PCI vendor id: `10DE`, `1002`, `8086`.
  pub fn from_pci_id(id: &str) -> Self {
    match id
      .trim()
      .trim_start_matches("0x")
      .to_ascii_uppercase()
      .as_str()
    {
      "10DE" => Self::Nvidia,
      "1002" | "1022" => Self::Amd,
      "8086" => Self::Intel,
      _ => Self::Other,
    }
  }

  /// From any text naming the card: `NVIDIA GeForce GTX 1660`, `Radeon`,
  /// `Intel(R) UHD Graphics`.
  pub fn from_name(name: &str) -> Self {
    let n = name.to_ascii_lowercase();
    if n.contains("nvidia") || n.contains("geforce") || n.contains("quadro") {
      Self::Nvidia
    } else if n.contains("amd") || n.contains("radeon") || n.contains("ati ") {
      Self::Amd
    } else if n.contains("intel") {
      Self::Intel
    } else {
      Self::Other
    }
  }

  pub fn label(self) -> &'static str {
    match self {
      Self::Nvidia => "NVIDIA",
      Self::Amd => "AMD",
      Self::Intel => "Intel",
      Self::Other => "other",
    }
  }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HostGpu {
  pub name: String,
  pub vendor: GpuVendor,
  /// PCI device id, like `21C4`, when Windows reported one.
  pub device_id: Option<String>,
}

/// Adapters that draw nothing real: remote desktop, virtual displays.
fn is_virtual_adapter(name: &str) -> bool {
  let n = name.to_ascii_lowercase();
  [
    "microsoft basic",
    "remote display",
    "virtual",
    "parsec",
    "spacedesk",
    "displaylink",
    "citrix",
    "vmware",
    "virtualbox",
    "hyper-v",
    "meta ",
  ]
  .iter()
  .any(|k| n.contains(k))
}

#[derive(Deserialize)]
#[serde(rename_all = "PascalCase")]
struct VideoController {
  name: Option<String>,
  #[serde(rename = "PNPDeviceID")]
  pnp_device_id: Option<String>,
}

/// The real graphics cards in the JSON PowerShell prints, virtual ones left
/// out. PowerShell prints an object for one card and an array for several.
pub fn parse_windows_video_controllers(json: &str) -> Vec<HostGpu> {
  let value: serde_json::Value = match serde_json::from_str(json.trim()) {
    Ok(v) => v,
    Err(_) => return Vec::new(),
  };
  let items = match value {
    serde_json::Value::Array(items) => items,
    other => vec![other],
  };
  items
    .into_iter()
    .filter_map(|item| serde_json::from_value::<VideoController>(item).ok())
    .filter_map(|c| {
      let name = c.name.unwrap_or_default();
      if name.is_empty() || is_virtual_adapter(&name) {
        return None;
      }
      let pnp = c.pnp_device_id.unwrap_or_default().to_ascii_uppercase();
      let field = |key: &str| {
        pnp.split(['\\', '&']).find_map(|part| {
          part
            .strip_prefix(key)
            .map(|v| v.chars().take(4).collect::<String>())
        })
      };
      let vendor = match field("VEN_").map(|id| GpuVendor::from_pci_id(&id)) {
        Some(v) if v != GpuVendor::Other => v,
        _ => GpuVendor::from_name(&name),
      };
      Some(HostGpu {
        name: name.trim().to_string(),
        vendor,
        device_id: field("DEV_"),
      })
    })
    .collect()
}

/// The parts of a Chromium WebGL renderer string on Windows:
/// `ANGLE (NVIDIA, NVIDIA GeForce GTX 1660 SUPER (0x000021C4) Direct3D11 vs_5_0 ps_5_0, D3D11)`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AngleRenderer {
  pub vendor_token: String,
  pub vendor: GpuVendor,
  pub model: String,
  pub device_id: Option<String>,
  pub backend: String,
}

pub fn parse_angle_renderer(renderer: &str) -> Option<AngleRenderer> {
  let inner = renderer.trim().strip_prefix("ANGLE (")?.strip_suffix(')')?;
  let (vendor_token, rest) = inner.split_once(", ")?;
  let (middle, backend) = rest.rsplit_once(", ")?;
  let device_id = middle.find("(0x").and_then(|start| {
    let hex: String = middle[start + 3..]
      .chars()
      .take_while(|c| c.is_ascii_hexdigit())
      .collect();
    (!hex.is_empty()).then(|| {
      let trimmed = hex.trim_start_matches('0');
      format!("{:0>4}", if trimmed.is_empty() { "0" } else { trimmed }).to_ascii_uppercase()
    })
  });
  let model = middle
    .split(" (0x")
    .next()
    .unwrap_or(middle)
    .split(" Direct3D")
    .next()
    .unwrap_or(middle)
    .trim()
    .to_string();
  Some(AngleRenderer {
    vendor: GpuVendor::from_name(vendor_token),
    vendor_token: vendor_token.to_string(),
    model,
    device_id,
    backend: backend.to_string(),
  })
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn one_card_as_an_object() {
    let json = r#"{"Name":"NVIDIA GeForce GTX 1660 SUPER","PNPDeviceID":"PCI\\VEN_10DE&DEV_21C4&SUBSYS_00000000&REV_A1\\4&1"}"#;
    let got = parse_windows_video_controllers(json);
    assert_eq!(got.len(), 1);
    assert_eq!(got[0].vendor, GpuVendor::Nvidia);
    assert_eq!(got[0].device_id.as_deref(), Some("21C4"));
  }

  #[test]
  fn laptop_with_two_cards_and_a_virtual_display() {
    let json = r#"[
      {"Name":"Intel(R) UHD Graphics 630","PNPDeviceID":"PCI\\VEN_8086&DEV_3E9B"},
      {"Name":"NVIDIA GeForce RTX 2060","PNPDeviceID":"PCI\\VEN_10DE&DEV_1F15"},
      {"Name":"Parsec Virtual Display Adapter","PNPDeviceID":"ROOT\\DISPLAY\\0000"},
      {"Name":"Microsoft Basic Display Adapter","PNPDeviceID":"PCI\\VEN_1234"}
    ]"#;
    let vendors: Vec<_> = parse_windows_video_controllers(json)
      .iter()
      .map(|g| g.vendor)
      .collect();
    assert_eq!(vendors, vec![GpuVendor::Intel, GpuVendor::Nvidia]);
  }

  #[test]
  fn garbage_gives_nothing() {
    assert!(parse_windows_video_controllers("not json").is_empty());
  }

  #[test]
  fn reads_an_angle_renderer() {
    let r = parse_angle_renderer(
      "ANGLE (NVIDIA, NVIDIA GeForce GTX 1660 SUPER (0x000021C4) Direct3D11 vs_5_0 ps_5_0, D3D11)",
    )
    .unwrap();
    assert_eq!(r.vendor, GpuVendor::Nvidia);
    assert_eq!(r.model, "NVIDIA GeForce GTX 1660 SUPER");
    assert_eq!(r.device_id.as_deref(), Some("21C4"));
    assert_eq!(r.backend, "D3D11");
  }

  #[test]
  fn reads_an_intel_renderer() {
    let r = parse_angle_renderer(
      "ANGLE (Intel, Intel(R) UHD Graphics 730 (0x00004692) Direct3D11 vs_5_0 ps_5_0, D3D11)",
    )
    .unwrap();
    assert_eq!(r.vendor, GpuVendor::Intel);
    assert_eq!(r.device_id.as_deref(), Some("4692"));
  }

  #[test]
  fn non_angle_strings_are_none() {
    assert!(parse_angle_renderer("Apple M2").is_none());
  }
}
