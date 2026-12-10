//! Distances and points on the map.

const EARTH_RADIUS_KM: f64 = 6371.0088;

/// Great-circle distance in km between two latitude/longitude points.
pub fn distance_km(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
  let (p1, p2) = (lat1.to_radians(), lat2.to_radians());
  let dp = (lat2 - lat1).to_radians();
  let dl = (lon2 - lon1).to_radians();
  let a = (dp / 2.0).sin().powi(2) + p1.cos() * p2.cos() * (dl / 2.0).sin().powi(2);
  2.0 * EARTH_RADIUS_KM * a.sqrt().asin()
}

/// The point `km` away from a start point, heading `bearing_deg` from north.
pub fn destination(lat: f64, lon: f64, bearing_deg: f64, km: f64) -> (f64, f64) {
  let d = km / EARTH_RADIUS_KM;
  let (p1, l1, b) = (lat.to_radians(), lon.to_radians(), bearing_deg.to_radians());
  let p2 = (p1.sin() * d.cos() + p1.cos() * d.sin() * b.cos()).asin();
  let l2 = l1 + (b.sin() * d.sin() * p1.cos()).atan2(d.cos() - p1.sin() * p2.sin());
  let lon2 = (l2.to_degrees() + 540.0) % 360.0 - 180.0;
  (p2.to_degrees(), lon2)
}

/// Rounds to `places` decimal places.
pub fn round_to(v: f64, places: i32) -> f64 {
  let f = 10f64.powi(places);
  (v * f).round() / f
}

/// How many decimal places a coordinate really carries (at most 8).
/// `32.7767` has 4, `-96.8` has 1.
pub fn decimal_places(v: f64) -> u32 {
  for places in 0..=8 {
    if (round_to(v, places as i32) - v).abs() < 1e-9 {
      return places;
    }
  }
  8
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn dallas_to_houston_is_about_362_km() {
    let d = distance_km(32.7767, -96.7970, 29.7604, -95.3698);
    assert!((d - 362.0).abs() < 5.0, "{d}");
  }

  #[test]
  fn destination_round_trips_the_distance() {
    for bearing in [0.0, 45.0, 133.0, 270.0] {
      let (lat, lon) = destination(32.7767, -96.7970, bearing, 9.5);
      assert!((distance_km(32.7767, -96.7970, lat, lon) - 9.5).abs() < 0.01);
    }
  }

  #[test]
  fn counts_decimal_places() {
    assert_eq!(decimal_places(32.7767), 4);
    assert_eq!(decimal_places(-96.8), 1);
    assert_eq!(decimal_places(32.784213), 6);
    assert_eq!(decimal_places(40.0), 0);
  }
}
