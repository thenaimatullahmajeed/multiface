//! MultiFace by Naimat: the logic that sits on top of Donut Browser.
//!
//! Everything here is plain Rust with no Tauri dependency, so it is tested
//! on its own and the app only adds thin commands around it.
//!
//! - [`proxy`]: one pasted line (or a whole list) becomes host, port,
//!   username, password and scheme.
//! - [`host`]: which GPU vendors this computer really has.
//! - [`validity`]: does a fingerprint look like one real device behind
//!   this proxy, or does something give it away.
//! - [`unique`]: the parts of a fingerprint MultiFace makes different per
//!   profile (canvas seed, geolocation) without touching the device data
//!   the browser generated as one coherent set.
//! - [`bench`]: CPU and RAM of a profile's processes, summed up.
//! - [`duplicates`]: profiles that would look like the same device.
//! - [`upload_folder`] and [`store`]: the folder a file picker opens in,
//!   per profile.

pub mod bench;
pub mod drive;
pub mod duplicates;
pub mod geo;
pub mod host;
pub mod icon;
pub mod proxy;
pub mod repost;
pub mod rng;
pub mod store;
pub mod unique;
pub mod upload_folder;
pub mod validity;
