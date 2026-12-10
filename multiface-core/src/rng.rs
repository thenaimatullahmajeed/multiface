//! A small seeded random generator (SplitMix64).
//!
//! Nothing here is cryptographic: it picks canvas seeds and map points. Being
//! seedable keeps every random rule reproducible in tests.

use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

pub struct Rng {
  state: u64,
}

static COUNTER: AtomicU64 = AtomicU64::new(0x9E37_79B9_7F4A_7C15);

impl Rng {
  pub fn seeded(seed: u64) -> Self {
    Self { state: seed }
  }

  /// A generator seeded from the clock, the process and a counter, so two
  /// calls in the same nanosecond still differ.
  pub fn from_entropy() -> Self {
    let nanos = SystemTime::now()
      .duration_since(UNIX_EPOCH)
      .map(|d| d.as_nanos() as u64)
      .unwrap_or(0);
    let count = COUNTER.fetch_add(0x9E37_79B9_7F4A_7C15, Ordering::Relaxed);
    let local = 0u8;
    let addr = &local as *const u8 as u64;
    let mut rng =
      Self::seeded(nanos ^ count.rotate_left(17) ^ addr ^ (std::process::id() as u64) << 32);
    rng.next_u64();
    rng
  }

  pub fn next_u64(&mut self) -> u64 {
    self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
    let mut z = self.state;
    z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    z ^ (z >> 31)
  }

  /// A float in `[0, 1)`.
  pub fn next_f64(&mut self) -> f64 {
    (self.next_u64() >> 11) as f64 / (1u64 << 53) as f64
  }

  /// A float in `[lo, hi)`.
  pub fn range_f64(&mut self, lo: f64, hi: f64) -> f64 {
    lo + (hi - lo) * self.next_f64()
  }

  /// An integer in `[lo, hi]`.
  pub fn range_u32(&mut self, lo: u32, hi: u32) -> u32 {
    let span = (hi - lo) as u64 + 1;
    lo + (self.next_u64() % span) as u32
  }

  /// `len` lowercase hex characters.
  pub fn hex(&mut self, len: usize) -> String {
    let mut out = String::with_capacity(len);
    while out.len() < len {
      out.push_str(&format!("{:016x}", self.next_u64()));
    }
    out.truncate(len);
    out
  }
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn same_seed_same_numbers() {
    let mut a = Rng::seeded(7);
    let mut b = Rng::seeded(7);
    for _ in 0..10 {
      assert_eq!(a.next_u64(), b.next_u64());
    }
  }

  #[test]
  fn ranges_stay_inside() {
    let mut r = Rng::seeded(1);
    for _ in 0..10_000 {
      let f = r.range_f64(3.0, 15.0);
      assert!((3.0..15.0).contains(&f));
      let n = r.range_u32(500, 2000);
      assert!((500..=2000).contains(&n));
    }
  }

  #[test]
  fn entropy_generators_differ() {
    assert_ne!(
      Rng::from_entropy().next_u64(),
      Rng::from_entropy().next_u64()
    );
  }

  #[test]
  fn hex_has_the_length_asked() {
    let mut r = Rng::seeded(3);
    let h = r.hex(16);
    assert_eq!(h.len(), 16);
    assert!(h.chars().all(|c| c.is_ascii_hexdigit()));
  }
}
