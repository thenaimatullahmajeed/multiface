//! MultiFace Benchmark mode: samples CPU and RAM of chosen profiles (or of
//! another app by process name, such as ixBrowser) once a second, so two
//! browsers can be compared on the same Autopilot Test Feed.
//!
//! The math lives in `multiface_core::bench`; this file only reads the
//! process table and keeps one run at a time.

use crate::profile::ProfileManager;
use multiface_core::bench::{self, Proc, Sample, Summary};
use serde::Serialize;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// The last hour of one-second samples is kept for the graph and CSV; a
/// longer run keeps one sample in ten after that.
const KEEP_FULL: usize = 3600;

struct Run {
  label: String,
  profile_ids: Vec<String>,
  name_filter: Option<String>,
  started: Instant,
  samples: Vec<Sample>,
  stop: Arc<AtomicBool>,
}

static RUN: Mutex<Option<Run>> = Mutex::new(None);

#[derive(Serialize)]
pub struct BenchStatus {
  running: bool,
  label: String,
  elapsed_s: u64,
  last: Option<Sample>,
  /// The last five minutes, for the live graph.
  recent: Vec<Sample>,
  summary: Option<Summary>,
}

#[derive(Serialize)]
pub struct BenchResult {
  summary: Summary,
  report: String,
  csv: String,
  saved_to: Option<String>,
}

fn total_ram_mb() -> f64 {
  use sysinfo::{MemoryRefreshKind, RefreshKind};
  let mut sys = crate::proxy_storage::process_table(RefreshKind::nothing());
  sys.refresh_memory_specifics(MemoryRefreshKind::nothing().with_ram());
  sys.total_memory() as f64 / (1024.0 * 1024.0)
}

fn root_pids(profile_ids: &[String]) -> Vec<u32> {
  let manager = ProfileManager::instance();
  profile_ids
    .iter()
    .filter_map(|id| manager.find_profile(id).ok())
    .filter_map(|p| p.process_id)
    .collect()
}

fn read_procs(sys: &mut sysinfo::System) -> Vec<Proc> {
  use sysinfo::{ProcessRefreshKind, ProcessesToUpdate};
  sys.refresh_processes_specifics(
    ProcessesToUpdate::All,
    true,
    ProcessRefreshKind::nothing().with_cpu().with_memory(),
  );
  sys
    .processes()
    .values()
    .map(|p| Proc {
      pid: p.pid().as_u32(),
      parent: p.parent().map(|x| x.as_u32()),
      name: p.name().to_string_lossy().into_owned(),
      cpu_one_core: p.cpu_usage() as f64,
      mem_bytes: p.memory(),
    })
    .collect()
}

fn sampler(stop: Arc<AtomicBool>, profile_ids: Vec<String>, name_filter: Option<String>) {
  let mut sys = crate::proxy_storage::process_table(sysinfo::RefreshKind::nothing());
  let cpus = std::thread::available_parallelism()
    .map(|n| n.get())
    .unwrap_or(1);
  // CPU usage is the difference between two refreshes: prime once.
  let _ = read_procs(&mut sys);
  let mut roots = root_pids(&profile_ids);
  let mut tick: u64 = 0;
  std::thread::sleep(sysinfo::MINIMUM_CPU_UPDATE_INTERVAL.max(Duration::from_millis(500)));
  while !stop.load(Ordering::Relaxed) {
    let t0 = Instant::now();
    if tick.is_multiple_of(5) {
      // A profile that was restarted has a new process.
      roots = root_pids(&profile_ids);
    }
    let procs = read_procs(&mut sys);
    let mut chosen = bench::tree(&procs, &roots);
    if let Some(f) = name_filter.as_deref() {
      chosen.extend(bench::by_name(&procs, f));
    }
    {
      let mut guard = RUN.lock().unwrap_or_else(|e| e.into_inner());
      let Some(run) = guard.as_mut() else { break };
      if !Arc::ptr_eq(&run.stop, &stop) {
        break;
      }
      let t_ms = run.started.elapsed().as_millis() as u64;
      run.samples.push(bench::sample(&procs, &chosen, cpus, t_ms));
      if run.samples.len() > KEEP_FULL * 2 {
        // Thin the oldest half to one sample in ten.
        let (old, new) = run.samples.split_at(KEEP_FULL);
        let mut thinned: Vec<Sample> = old.iter().step_by(10).copied().collect();
        thinned.extend_from_slice(new);
        run.samples = thinned;
      }
    }
    tick += 1;
    if let Some(rest) = Duration::from_secs(1).checked_sub(t0.elapsed()) {
      std::thread::sleep(rest);
    }
  }
}

#[tauri::command]
pub fn multiface_bench_start(
  profile_ids: Vec<String>,
  name_filter: Option<String>,
  label: Option<String>,
) -> Result<(), String> {
  let name_filter = name_filter
    .map(|s| s.trim().to_string())
    .filter(|s| !s.is_empty());
  if profile_ids.is_empty() && name_filter.is_none() {
    return Err(serde_json::json!({ "code": "MULTIFACE_BENCH_NOTHING" }).to_string());
  }
  let mut guard = RUN.lock().unwrap_or_else(|e| e.into_inner());
  if let Some(old) = guard.take() {
    old.stop.store(true, Ordering::Relaxed);
  }
  let stop = Arc::new(AtomicBool::new(false));
  let label = label
    .map(|s| s.trim().to_string())
    .filter(|s| !s.is_empty())
    .unwrap_or_else(|| match &name_filter {
      Some(f) if profile_ids.is_empty() => f.clone(),
      _ => "MultiFace".to_string(),
    });
  *guard = Some(Run {
    label,
    profile_ids: profile_ids.clone(),
    name_filter: name_filter.clone(),
    started: Instant::now(),
    samples: Vec::new(),
    stop: stop.clone(),
  });
  drop(guard);
  std::thread::Builder::new()
    .name("multiface-bench".into())
    .spawn(move || sampler(stop, profile_ids, name_filter))
    .map_err(|e| e.to_string())?;
  log::info!("Benchmark started");
  Ok(())
}

fn profiles_measured(run: &Run) -> u32 {
  (run.profile_ids.len() as u32).max(u32::from(run.name_filter.is_some()))
}

#[tauri::command]
pub fn multiface_bench_status() -> BenchStatus {
  let guard = RUN.lock().unwrap_or_else(|e| e.into_inner());
  match guard.as_ref() {
    None => BenchStatus {
      running: false,
      label: String::new(),
      elapsed_s: 0,
      last: None,
      recent: Vec::new(),
      summary: None,
    },
    Some(run) => {
      let from = run.samples.len().saturating_sub(300);
      BenchStatus {
        running: !run.stop.load(Ordering::Relaxed),
        label: run.label.clone(),
        elapsed_s: run.started.elapsed().as_secs(),
        last: run.samples.last().copied(),
        recent: run.samples[from..].to_vec(),
        summary: Some(bench::summarize(
          &run.label,
          &run.samples,
          profiles_measured(run),
          0.0,
        )),
      }
    }
  }
}

#[tauri::command]
pub fn multiface_bench_stop() -> Result<BenchResult, String> {
  let run = {
    let mut guard = RUN.lock().unwrap_or_else(|e| e.into_inner());
    guard.take()
  };
  let Some(run) = run else {
    return Err(serde_json::json!({ "code": "MULTIFACE_BENCH_NOT_RUNNING" }).to_string());
  };
  run.stop.store(true, Ordering::Relaxed);
  let summary = bench::summarize(
    &run.label,
    &run.samples,
    profiles_measured(&run),
    total_ram_mb(),
  );
  let report = bench::report(&summary);
  let csv = bench::to_csv(&run.samples);
  let saved_to = save(&summary, &csv);
  log::info!(
    "Benchmark stopped samples={} duration_s={}",
    summary.samples,
    summary.duration_s
  );
  Ok(BenchResult {
    summary,
    report,
    csv,
    saved_to,
  })
}

/// Every finished run is kept as CSV + JSON under `benchmarks/`, so runs can
/// be compared later or opened in Excel.
fn save(summary: &Summary, csv: &str) -> Option<String> {
  let dir = crate::app_dirs::data_dir().join("benchmarks");
  std::fs::create_dir_all(&dir).ok()?;
  let stamp = std::time::SystemTime::now()
    .duration_since(std::time::UNIX_EPOCH)
    .map(|d| d.as_secs())
    .unwrap_or(0);
  let safe: String = summary
    .label
    .chars()
    .map(|c| if c.is_ascii_alphanumeric() { c } else { '-' })
    .collect();
  let base = dir.join(format!("{stamp}-{safe}"));
  std::fs::write(base.with_extension("csv"), csv).ok()?;
  std::fs::write(
    base.with_extension("json"),
    serde_json::to_string_pretty(summary).ok()?,
  )
  .ok()?;
  Some(base.with_extension("csv").to_string_lossy().into_owned())
}

/// The summaries of earlier runs, newest first.
#[tauri::command]
pub fn multiface_bench_history() -> Vec<serde_json::Value> {
  let dir = crate::app_dirs::data_dir().join("benchmarks");
  let mut files: Vec<_> = std::fs::read_dir(&dir)
    .into_iter()
    .flatten()
    .flatten()
    .map(|e| e.path())
    .filter(|p| p.extension().is_some_and(|x| x == "json"))
    .collect();
  files.sort();
  files.reverse();
  files
    .into_iter()
    .take(20)
    .filter_map(|p| serde_json::from_str(&std::fs::read_to_string(p).ok()?).ok())
    .collect()
}
