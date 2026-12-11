//! Benchmark mode: the numbers behind a CPU/RAM run.
//!
//! The app samples the browser's processes once a second; this module turns
//! the process table into "which processes belong to the profile" and the
//! samples into a summary, a CSV file and a short report the user can paste.

use serde::Serialize;
use std::collections::{HashMap, HashSet};

/// One process as the sampler saw it.
#[derive(Debug, Clone, PartialEq)]
pub struct Proc {
  pub pid: u32,
  pub parent: Option<u32>,
  pub name: String,
  /// Percent of ONE core, as the OS reports it (can be > 100).
  pub cpu_one_core: f64,
  pub mem_bytes: u64,
}

/// Every process under the given roots (the roots included), following
/// parent links. A parent loop in a broken table can't hang this.
pub fn tree(procs: &[Proc], roots: &[u32]) -> HashSet<u32> {
  let mut children: HashMap<u32, Vec<u32>> = HashMap::new();
  let known: HashSet<u32> = procs.iter().map(|p| p.pid).collect();
  for p in procs {
    if let Some(parent) = p.parent {
      if parent != p.pid {
        children.entry(parent).or_default().push(p.pid);
      }
    }
  }
  let mut out = HashSet::new();
  let mut stack: Vec<u32> = roots
    .iter()
    .copied()
    .filter(|r| known.contains(r))
    .collect();
  while let Some(pid) = stack.pop() {
    if out.insert(pid) {
      if let Some(kids) = children.get(&pid) {
        stack.extend(kids.iter().copied());
      }
    }
  }
  out
}

/// Processes whose name contains `filter` (case-insensitive), plus all of
/// their children. Used to measure another browser, such as ixBrowser.
pub fn by_name(procs: &[Proc], filter: &str) -> HashSet<u32> {
  let f = filter.trim().to_lowercase();
  if f.is_empty() {
    return HashSet::new();
  }
  let roots: Vec<u32> = procs
    .iter()
    .filter(|p| p.name.to_lowercase().contains(&f))
    .map(|p| p.pid)
    .collect();
  tree(procs, &roots)
}

/// One second of a run.
#[derive(Debug, Clone, Copy, PartialEq, Serialize)]
pub struct Sample {
  /// Milliseconds since the run started.
  pub t_ms: u64,
  /// Percent of the WHOLE machine, like Task Manager's CPU column.
  pub cpu_pct: f64,
  pub ram_mb: f64,
  pub procs: u32,
}

/// Adds up the chosen processes into one sample.
pub fn sample(procs: &[Proc], chosen: &HashSet<u32>, logical_cpus: usize, t_ms: u64) -> Sample {
  let cpus = logical_cpus.max(1) as f64;
  let (mut cpu, mut mem, mut n) = (0.0, 0u64, 0u32);
  for p in procs.iter().filter(|p| chosen.contains(&p.pid)) {
    cpu += p.cpu_one_core.max(0.0);
    mem += p.mem_bytes;
    n += 1;
  }
  Sample {
    t_ms,
    cpu_pct: (cpu / cpus).min(100.0),
    ram_mb: mem as f64 / (1024.0 * 1024.0),
    procs: n,
  }
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Summary {
  pub label: String,
  pub samples: usize,
  pub duration_s: u64,
  pub cpu_avg: f64,
  pub cpu_p95: f64,
  pub cpu_max: f64,
  pub ram_avg_mb: f64,
  pub ram_peak_mb: f64,
  pub ram_last_mb: f64,
  /// RAM at the end minus RAM after the first minute: a steady climb over
  /// hours points at a leak.
  pub ram_growth_mb: f64,
  pub procs_max: u32,
  pub profiles: u32,
  /// How many more profiles like these fit on this PC, keeping 20% of RAM
  /// and CPU free. `None` until there is enough data.
  pub fit_by_ram: Option<u32>,
  pub fit_by_cpu: Option<u32>,
}

fn percentile(sorted: &[f64], p: f64) -> f64 {
  if sorted.is_empty() {
    return 0.0;
  }
  let idx = ((sorted.len() - 1) as f64 * p).round() as usize;
  sorted[idx.min(sorted.len() - 1)]
}

fn round1(x: f64) -> f64 {
  (x * 10.0).round() / 10.0
}

/// The first samples of a run are the browser starting up; they are left
/// out of the averages so a short run isn't dominated by them.
pub const WARMUP_MS: u64 = 10_000;

pub fn summarize(label: &str, samples: &[Sample], profiles: u32, total_ram_mb: f64) -> Summary {
  let steady: Vec<&Sample> = {
    let s: Vec<&Sample> = samples.iter().filter(|s| s.t_ms >= WARMUP_MS).collect();
    if s.len() >= 5 {
      s
    } else {
      samples.iter().collect()
    }
  };
  let n = steady.len();
  let mut cpus: Vec<f64> = steady.iter().map(|s| s.cpu_pct).collect();
  cpus.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
  let avg = |f: &dyn Fn(&Sample) -> f64| {
    if n == 0 {
      0.0
    } else {
      steady.iter().map(|s| f(s)).sum::<f64>() / n as f64
    }
  };
  let cpu_avg = avg(&|s| s.cpu_pct);
  let ram_avg = avg(&|s| s.ram_mb);
  let ram_peak = samples.iter().map(|s| s.ram_mb).fold(0.0, f64::max);
  let ram_last = samples.last().map(|s| s.ram_mb).unwrap_or(0.0);
  let after_minute = samples.iter().find(|s| s.t_ms >= 60_000).map(|s| s.ram_mb);
  let profiles = profiles.max(1);
  let per_ram = ram_avg / profiles as f64;
  let per_cpu = cpu_avg / profiles as f64;
  let enough = n >= 5;
  Summary {
    label: label.to_string(),
    samples: samples.len(),
    duration_s: samples.last().map(|s| s.t_ms / 1000).unwrap_or(0),
    cpu_avg: round1(cpu_avg),
    cpu_p95: round1(percentile(&cpus, 0.95)),
    cpu_max: round1(cpus.last().copied().unwrap_or(0.0)),
    ram_avg_mb: round1(ram_avg),
    ram_peak_mb: round1(ram_peak),
    ram_last_mb: round1(ram_last),
    ram_growth_mb: round1(after_minute.map(|m| ram_last - m).unwrap_or(0.0)),
    procs_max: samples.iter().map(|s| s.procs).max().unwrap_or(0),
    profiles,
    fit_by_ram: (enough && per_ram > 1.0 && total_ram_mb > 0.0)
      .then(|| ((total_ram_mb * 0.8) / per_ram).floor() as u32),
    fit_by_cpu: (enough && per_cpu > 0.05).then(|| (80.0 / per_cpu).floor() as u32),
  }
}

pub fn to_csv(samples: &[Sample]) -> String {
  let mut out = String::from("seconds,cpu_percent,ram_mb,processes\n");
  for s in samples {
    out.push_str(&format!(
      "{:.1},{:.2},{:.1},{}\n",
      s.t_ms as f64 / 1000.0,
      s.cpu_pct,
      s.ram_mb,
      s.procs
    ));
  }
  out
}

fn hms(secs: u64) -> String {
  format!("{}:{:02}:{:02}", secs / 3600, secs / 60 % 60, secs % 60)
}

/// Plain text to paste into a chat or a note.
pub fn report(s: &Summary) -> String {
  let fit = match (s.fit_by_ram, s.fit_by_cpu) {
    (Some(r), Some(c)) => format!(
      "about {} profiles (RAM allows {r}, CPU allows {c})",
      r.min(c)
    ),
    (Some(r), None) => format!("about {r} profiles (by RAM)"),
    (None, Some(c)) => format!("about {c} profiles (by CPU)"),
    (None, None) => "run longer to estimate".to_string(),
  };
  format!(
    "MultiFace benchmark: {label}\n\
     Duration: {dur} ({n} samples, {p} profile(s), up to {procs} processes)\n\
     CPU: avg {ca}% · p95 {cp}% · max {cm}%\n\
     RAM: avg {ra} MB · peak {rp} MB · end {rl} MB · growth after 1st minute {rg:+} MB\n\
     Fits on this PC: {fit}\n",
    label = s.label,
    dur = hms(s.duration_s),
    n = s.samples,
    p = s.profiles,
    procs = s.procs_max,
    ca = s.cpu_avg,
    cp = s.cpu_p95,
    cm = s.cpu_max,
    ra = s.ram_avg_mb,
    rp = s.ram_peak_mb,
    rl = s.ram_last_mb,
    rg = s.ram_growth_mb,
  )
}

#[cfg(test)]
mod tests {
  use super::*;

  fn p(pid: u32, parent: Option<u32>, name: &str, cpu: f64, mb: u64) -> Proc {
    Proc {
      pid,
      parent,
      name: name.into(),
      cpu_one_core: cpu,
      mem_bytes: mb * 1024 * 1024,
    }
  }

  fn table() -> Vec<Proc> {
    vec![
      p(1, None, "explorer.exe", 1.0, 100),
      p(10, Some(1), "wayfern.exe", 20.0, 200),
      p(11, Some(10), "wayfern.exe", 40.0, 300),
      p(12, Some(11), "wayfern.exe", 10.0, 50),
      p(20, Some(1), "ixBrowser.exe", 5.0, 150),
      p(21, Some(20), "chrome.exe", 15.0, 250),
    ]
  }

  #[test]
  fn tree_follows_children_only() {
    let t = tree(&table(), &[10]);
    assert_eq!(t, HashSet::from([10, 11, 12]));
  }

  #[test]
  fn tree_ignores_missing_roots_and_loops() {
    let mut procs = table();
    procs.push(p(30, Some(31), "a", 0.0, 1));
    procs.push(p(31, Some(30), "b", 0.0, 1));
    assert!(tree(&procs, &[999]).is_empty());
    assert_eq!(tree(&procs, &[30]), HashSet::from([30, 31]));
  }

  #[test]
  fn by_name_is_case_insensitive_and_takes_children() {
    assert_eq!(by_name(&table(), "IXBROWSER"), HashSet::from([20, 21]));
    assert!(by_name(&table(), "  ").is_empty());
  }

  #[test]
  fn sample_is_share_of_whole_machine() {
    let s = sample(&table(), &tree(&table(), &[10]), 4, 1000);
    assert!((s.cpu_pct - 17.5).abs() < 1e-9);
    assert!((s.ram_mb - 550.0).abs() < 1e-9);
    assert_eq!(s.procs, 3);
  }

  #[test]
  fn sample_caps_at_100() {
    let procs = vec![p(1, None, "x", 900.0, 1)];
    let s = sample(&procs, &HashSet::from([1]), 2, 0);
    assert_eq!(s.cpu_pct, 100.0);
  }

  fn run(secs: u64, cpu: f64, ram: impl Fn(u64) -> f64) -> Vec<Sample> {
    (0..=secs)
      .map(|t| Sample {
        t_ms: t * 1000,
        cpu_pct: cpu,
        ram_mb: ram(t),
        procs: 5,
      })
      .collect()
  }

  #[test]
  fn summary_skips_warmup_and_estimates_fit() {
    let mut s = run(120, 10.0, |_| 1000.0);
    s[0].cpu_pct = 100.0; // start-up spike
    let sum = summarize("Wayfern", &s, 2, 16_000.0);
    assert_eq!(sum.cpu_avg, 10.0);
    assert_eq!(sum.duration_s, 120);
    assert_eq!(sum.fit_by_ram, Some(25)); // 12800 / 500
    assert_eq!(sum.fit_by_cpu, Some(16)); // 80 / 5
    assert!(report(&sum).contains("about 16 profiles"));
  }

  #[test]
  fn growth_measures_a_leak() {
    let s = run(600, 5.0, |t| 800.0 + t as f64);
    let sum = summarize("leak", &s, 1, 8000.0);
    assert_eq!(sum.ram_growth_mb, 540.0);
    assert_eq!(sum.ram_peak_mb, 1400.0);
  }

  #[test]
  fn short_or_empty_runs_do_not_guess() {
    let sum = summarize("x", &[], 1, 8000.0);
    assert_eq!(sum.fit_by_ram, None);
    assert!(report(&sum).contains("run longer"));
  }

  #[test]
  fn csv_has_header_and_rows() {
    let csv = to_csv(&run(2, 3.0, |_| 10.0));
    assert_eq!(csv.lines().count(), 4);
    assert!(csv.starts_with("seconds,cpu_percent"));
  }
}
