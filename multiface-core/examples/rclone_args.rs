//! Prints the rclone arguments MultiFace uses, one per line, for the CI check
//! that runs them against a real rclone: `serve <port> <store> <cache>` or
//! `bisync <store> <workdir> <resync:0|1>`.

fn main() {
  let a: Vec<String> = std::env::args().skip(1).collect();
  let out = match a.first().map(String::as_str) {
    Some("serve") => multiface_core::drive::rclone_serve_args(
      a[1].parse().expect("port"),
      "testkey",
      "testsecret",
      &a[2],
      &a[3],
    ),
    Some("bisync") => multiface_core::drive::rclone_bisync_args(&a[1], &a[2], a[3] == "1"),
    _ => panic!("serve|bisync"),
  };
  for x in out {
    println!("{x}");
  }
}
