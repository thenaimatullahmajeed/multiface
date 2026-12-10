//! The Duplicate Checker: which profiles would look like the same device.
//!
//! Two profiles with the same GPU model, cores and screen are normal: many
//! people own the same PC. What links them is the canvas seed (two profiles
//! drawing identical canvas images) or the whole device signature being
//! identical. Those are what this reports.

use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProfileFingerprint {
  pub id: String,
  pub name: String,
  pub fingerprint: Value,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DuplicateKind {
  /// Same canvas seed: the profiles draw identical canvas images.
  CanvasSeed,
  /// Same user agent, GPU, cores, memory, screen and seed.
  FullSignature,
  /// Same GPS point.
  Location,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DuplicateGroup {
  pub kind: DuplicateKind,
  pub value: String,
  /// Profile ids, in the order given.
  pub profiles: Vec<String>,
}

fn text(fp: &Value, key: &str) -> String {
  match fp.get(key) {
    Some(Value::String(s)) => s.clone(),
    Some(Value::Null) | None => String::new(),
    Some(v) => v.to_string(),
  }
}

/// Every group of two or more profiles that share something that links them.
pub fn find_duplicates(profiles: &[ProfileFingerprint]) -> Vec<DuplicateGroup> {
  let mut out = Vec::new();
  let mut group = |kind: DuplicateKind, key_of: &dyn Fn(&Value) -> Option<String>| {
    let mut by_key: BTreeMap<String, Vec<String>> = BTreeMap::new();
    for p in profiles {
      if let Some(k) = key_of(&p.fingerprint) {
        by_key.entry(k).or_default().push(p.id.clone());
      }
    }
    for (value, ids) in by_key {
      if ids.len() > 1 {
        out.push(DuplicateGroup {
          kind,
          value,
          profiles: ids,
        });
      }
    }
  };

  group(DuplicateKind::CanvasSeed, &|fp| {
    Some(text(fp, "canvasNoiseSeed")).filter(|s| !s.is_empty())
  });
  group(DuplicateKind::FullSignature, &|fp| {
    let parts = [
      "userAgent",
      "webglRenderer",
      "hardwareConcurrency",
      "deviceMemory",
      "screenWidth",
      "screenHeight",
      "canvasNoiseSeed",
    ]
    .map(|k| text(fp, k));
    (!parts.iter().all(String::is_empty)).then(|| parts.join(" | "))
  });
  group(DuplicateKind::Location, &|fp| {
    let (lat, lon) = (
      fp.get("latitude")?.as_f64()?,
      fp.get("longitude")?.as_f64()?,
    );
    Some(format!("{lat:.6},{lon:.6}"))
  });
  out
}

/// The duplicate groups one profile belongs to.
pub fn duplicates_of<'a>(
  groups: &'a [DuplicateGroup],
  profile_id: &str,
) -> Vec<&'a DuplicateGroup> {
  groups
    .iter()
    .filter(|g| g.profiles.iter().any(|p| p == profile_id))
    .collect()
}

#[cfg(test)]
mod tests {
  use super::*;
  use serde_json::json;

  fn p(id: &str, fp: Value) -> ProfileFingerprint {
    ProfileFingerprint {
      id: id.into(),
      name: id.into(),
      fingerprint: fp,
    }
  }

  #[test]
  fn same_hardware_alone_is_not_a_duplicate() {
    let a = json!({ "webglRenderer": "X", "hardwareConcurrency": 12, "canvasNoiseSeed": "1", "latitude": 1.0, "longitude": 2.0 });
    let b = json!({ "webglRenderer": "X", "hardwareConcurrency": 12, "canvasNoiseSeed": "2", "latitude": 1.5, "longitude": 2.0 });
    assert!(find_duplicates(&[p("a", a), p("b", b)]).is_empty());
  }

  #[test]
  fn shared_canvas_seed_is_reported() {
    let a = json!({ "canvasNoiseSeed": "abc" });
    let b = json!({ "canvasNoiseSeed": "abc", "webglRenderer": "Y" });
    let c = json!({ "canvasNoiseSeed": "def" });
    let groups = find_duplicates(&[p("a", a), p("b", b), p("c", c)]);
    assert_eq!(groups.len(), 1);
    assert_eq!(groups[0].kind, DuplicateKind::CanvasSeed);
    assert_eq!(groups[0].profiles, vec!["a", "b"]);
    assert_eq!(duplicates_of(&groups, "c").len(), 0);
  }

  #[test]
  fn cloned_profile_is_reported_every_way() {
    let fp = json!({ "userAgent": "UA", "canvasNoiseSeed": "s", "latitude": 32.861437, "longitude": -96.733512 });
    let groups = find_duplicates(&[p("a", fp.clone()), p("b", fp)]);
    let kinds: Vec<_> = groups.iter().map(|g| g.kind).collect();
    assert_eq!(
      kinds,
      vec![
        DuplicateKind::CanvasSeed,
        DuplicateKind::FullSignature,
        DuplicateKind::Location
      ]
    );
  }
}
