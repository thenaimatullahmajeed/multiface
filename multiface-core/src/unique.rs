//! Make unique: what MultiFace changes so a profile is its own device.
//!
//! Wayfern generates the device itself (CPU, RAM, GPU with its full WebGL
//! parameter tables, screen, fonts, canvas noise) as one coherent set taken
//! from real hardware. Rewriting a GPU name by hand would leave its WebGL
//! tables describing another card, so MultiFace never does that. Instead:
//!
//! 1. The app asks Wayfern for a new device.
//! 2. [`plan`] reads it and says whether it should be drawn again: its GPU
//!    maker is not one this PC has, or its canvas seed is one another profile
//!    already uses. The app redraws at most [`MAX_REDRAWS`] times, because
//!    Wayfern limits how many devices it generates per hour.
//! 3. [`plan`] also gives the location MultiFace sets on top: a GPS point in
//!    a residential ring 3–15 km from the IP's city centre, with 6 decimals
//!    and a Wi-Fi-like accuracy of 500–2000 m.

use crate::geo::{destination, round_to};
use crate::host::{parse_angle_renderer, GpuVendor};
use crate::rng::Rng;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::HashSet;

/// How far from the IP's city centre a profile's GPS may land, in km.
pub const RING_KM: (f64, f64) = (3.0, 15.0);
/// Location accuracy range for a desktop without GPS, in metres.
pub const ACCURACY_M: (u32, u32) = (500, 2000);
/// The most devices the app asks Wayfern for in one press of the button.
pub const MAX_REDRAWS: u32 = 3;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct UniqueInputs {
  /// Canvas seeds the other profiles on this PC already use.
  #[serde(default)]
  pub used_canvas_seeds: Vec<String>,
  /// Real GPU vendors of this PC.
  #[serde(default)]
  pub host_gpu_vendors: Vec<GpuVendor>,
  /// The browser draws on the CPU (SwiftShader), so the real GPU maker
  /// does not matter and is never a reason to redraw.
  #[serde(default)]
  pub software_rendering: bool,
  /// The exit city's centre from the proxy check.
  #[serde(default)]
  pub exit_latitude: Option<f64>,
  #[serde(default)]
  pub exit_longitude: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UniquePlan {
  /// Location keys (`latitude`, `longitude`, `accuracy`) to set.
  pub overrides: Map<String, Value>,
  /// Why the device itself should be generated again, if it should.
  pub redraw_reason: Option<String>,
}

/// A fresh canvas seed that is not in `used`, for fingerprint editors that
/// set the seed by hand.
pub fn new_canvas_seed(rng: &mut Rng, used: &HashSet<String>) -> String {
  loop {
    let seed = rng.hex(16);
    if !used.contains(&seed) {
      return seed;
    }
  }
}

/// A point in the residential ring around a city centre. Distances are
/// drawn so the points spread evenly over the ring's area, not bunched
/// near the inside edge.
pub fn residential_point(rng: &mut Rng, lat: f64, lon: f64) -> (f64, f64, u32) {
  let (r0, r1) = RING_KM;
  let km = (rng.range_f64(r0 * r0, r1 * r1)).sqrt();
  let bearing = rng.range_f64(0.0, 360.0);
  let (plat, plon) = destination(lat, lon, bearing, km);
  // Six decimals, and never one that rounds shorter (a trailing zero would
  // print as five).
  let mut lat6 = round_to(plat, 6);
  let mut lon6 = round_to(plon, 6);
  if crate::geo::decimal_places(lat6) < 6 {
    lat6 = round_to(lat6 + 0.000001, 6);
  }
  if crate::geo::decimal_places(lon6) < 6 {
    lon6 = round_to(lon6 + 0.000001, 6);
  }
  let mut accuracy = rng.range_u32(ACCURACY_M.0, ACCURACY_M.1);
  if accuracy.is_multiple_of(50) {
    accuracy += 7; // round numbers look typed in
  }
  (lat6, lon6, accuracy)
}

/// What to add to a freshly generated fingerprint, and whether to redraw it.
pub fn plan(rng: &mut Rng, fingerprint: &Value, inputs: &UniqueInputs) -> UniquePlan {
  let mut overrides = Map::new();
  if let (Some(lat), Some(lon)) = (inputs.exit_latitude, inputs.exit_longitude) {
    let (plat, plon, acc) = residential_point(rng, lat, lon);
    overrides.insert("latitude".into(), json!(plat));
    overrides.insert("longitude".into(), json!(plon));
    overrides.insert("accuracy".into(), json!(acc));
  }

  let seed = fingerprint.get("canvasNoiseSeed").and_then(Value::as_str);
  let seed_taken =
    seed.is_some_and(|s| !s.is_empty() && inputs.used_canvas_seeds.iter().any(|u| u == s));
  let host: &[GpuVendor] = if inputs.software_rendering {
    &[]
  } else {
    &inputs.host_gpu_vendors
  };
  let redraw_reason = gpu_redraw_reason(fingerprint, host).or_else(|| {
    seed_taken.then(|| "The new device draws the same canvas as another profile".to_string())
  });
  UniquePlan {
    overrides,
    redraw_reason,
  }
}

fn gpu_redraw_reason(fingerprint: &Value, host: &[GpuVendor]) -> Option<String> {
  if host.is_empty() {
    return None;
  }
  let renderer = fingerprint.get("webglRenderer").and_then(Value::as_str)?;
  let vendor = parse_angle_renderer(renderer)
    .map(|a| a.vendor)
    .unwrap_or_else(|| GpuVendor::from_name(renderer));
  (!host.contains(&vendor)).then(|| {
    format!(
      "The new device has a {} GPU but this PC draws with {}",
      vendor.label(),
      host
        .iter()
        .map(|v| v.label())
        .collect::<Vec<_>>()
        .join(" and ")
    )
  })
}

/// Writes `overrides` into the fingerprint JSON object.
pub fn apply(fingerprint: &mut Value, overrides: &Map<String, Value>) {
  if !fingerprint.is_object() {
    *fingerprint = Value::Object(Map::new());
  }
  let obj = fingerprint.as_object_mut().expect("object");
  for (k, v) in overrides {
    obj.insert(k.clone(), v.clone());
  }
}

#[cfg(test)]
mod tests {
  use super::*;
  use crate::geo::{decimal_places, distance_km};

  #[test]
  fn residential_points_stay_in_the_ring() {
    let mut rng = Rng::seeded(42);
    for _ in 0..2000 {
      let (lat, lon, acc) = residential_point(&mut rng, 32.7767, -96.7970);
      let d = distance_km(32.7767, -96.7970, lat, lon);
      assert!((RING_KM.0 - 0.01..=RING_KM.1 + 0.01).contains(&d), "{d}");
      assert_eq!(decimal_places(lat), 6, "{lat}");
      assert_eq!(decimal_places(lon), 6, "{lon}");
      assert!((ACCURACY_M.0..=ACCURACY_M.1 + 7).contains(&acc));
      assert_ne!(acc % 50, 0);
    }
  }

  #[test]
  fn new_canvas_seeds_skip_used_ones() {
    let mut rng = Rng::seeded(1);
    let used: HashSet<String> = (0..50).map(|_| Rng::seeded(1).hex(16)).collect();
    let seed = new_canvas_seed(&mut rng, &used);
    assert!(!used.contains(&seed));
    assert_eq!(seed.len(), 16);
  }

  #[test]
  fn a_canvas_seed_another_profile_uses_asks_for_a_redraw() {
    let mut rng = Rng::seeded(1);
    let fp = json!({ "canvasNoiseSeed": "aaaa" });
    assert!(plan(&mut rng, &fp, &UniqueInputs::default())
      .redraw_reason
      .is_none());
    let taken = UniqueInputs {
      used_canvas_seeds: vec!["aaaa".into()],
      ..Default::default()
    };
    assert!(plan(&mut rng, &fp, &taken).redraw_reason.is_some());
    assert!(plan(&mut rng, &json!({}), &taken).redraw_reason.is_none());
  }

  #[test]
  fn gps_is_only_moved_when_the_exit_is_known() {
    let mut rng = Rng::seeded(2);
    let fp = json!({ "canvasNoiseSeed": "x" });
    assert!(!plan(&mut rng, &fp, &UniqueInputs::default())
      .overrides
      .contains_key("latitude"));
    let inputs = UniqueInputs {
      exit_latitude: Some(51.5072),
      exit_longitude: Some(-0.1276),
      ..Default::default()
    };
    let p = plan(&mut rng, &fp, &inputs);
    assert!(p.overrides.contains_key("latitude") && p.overrides.contains_key("accuracy"));
  }

  #[test]
  fn foreign_gpu_maker_asks_for_a_redraw() {
    let mut rng = Rng::seeded(3);
    let fp = json!({
      "canvasNoiseSeed": "x",
      "webglRenderer": "ANGLE (AMD, AMD Radeon RX 6600 (0x000073FF) Direct3D11 vs_5_0 ps_5_0, D3D11)"
    });
    let inputs = UniqueInputs {
      host_gpu_vendors: vec![GpuVendor::Nvidia],
      ..Default::default()
    };
    assert!(plan(&mut rng, &fp, &inputs).redraw_reason.is_some());
    let same = UniqueInputs {
      host_gpu_vendors: vec![GpuVendor::Amd],
      ..Default::default()
    };
    assert!(plan(&mut rng, &fp, &same).redraw_reason.is_none());
    let software = UniqueInputs {
      host_gpu_vendors: vec![GpuVendor::Nvidia],
      software_rendering: true,
      ..Default::default()
    };
    assert!(plan(&mut rng, &fp, &software).redraw_reason.is_none());
  }

  #[test]
  fn apply_writes_the_keys() {
    let mut fp = json!({ "a": 1 });
    let mut o = Map::new();
    o.insert("b".into(), json!(2));
    apply(&mut fp, &o);
    assert_eq!(fp, json!({ "a": 1, "b": 2 }));
  }
}
