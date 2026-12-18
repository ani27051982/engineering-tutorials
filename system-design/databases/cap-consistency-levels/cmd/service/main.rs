//! The key-value service as a program.
//!
//! ```text
//! cargo run --release --bin kv-service -- --addr 127.0.0.1:18118
//! curl -X PUT --data 'hello' 'http://127.0.0.1:18118/kv/greeting?cl=quorum'
//! curl 'http://127.0.0.1:18118/kv/greeting?cl=one&region=eu-west'
//! curl -X POST 'http://127.0.0.1:18118/admin/partition'
//! curl 'http://127.0.0.1:18118/metrics'
//! ```
//!
//! Flags: `--addr HOST:PORT`, `--resolution lww|vector-clock`,
//! `--read-repair off|async|blocking`, `--sloppy` (sloppy quorum with
//! hinted handoff to fallback nodes), `--no-hints`, `--no-anti-entropy`,
//! `--timeout-ms N`, `--seed N`.
//!
//! Author: Animesh Kumar Dubey

use cap_consistency_levels::cluster::{ClusterConfig, ReadRepair};
use cap_consistency_levels::http::Server;
use cap_consistency_levels::server::KvService;
use cap_consistency_levels::version::Resolution;
use std::sync::Arc;

fn usage() -> ! {
    eprintln!(
        "usage: kv-service [--addr HOST:PORT] [--resolution lww|vector-clock] [--read-repair off|async|blocking]\n                  [--sloppy] [--no-hints] [--no-anti-entropy] [--timeout-ms N] [--seed N]"
    );
    std::process::exit(2)
}

fn num(v: &str) -> u64 {
    v.parse().unwrap_or_else(|_| usage())
}

fn main() {
    let mut addr = "127.0.0.1:18118".to_string();
    let mut cfg = ClusterConfig::two_regions();
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        match flag.as_str() {
            "--sloppy" => {
                cfg.sloppy = true;
                continue;
            }
            "--no-hints" => {
                cfg.hints = false;
                continue;
            }
            "--no-anti-entropy" => {
                cfg.anti_entropy_ms = None;
                continue;
            }
            _ => {}
        }
        let value = args.next().unwrap_or_else(|| usage());
        match flag.as_str() {
            "--addr" => addr = value,
            "--resolution" => {
                cfg.resolution = match value.as_str() {
                    "lww" => Resolution::Lww,
                    "vector-clock" => Resolution::VectorClock,
                    _ => usage(),
                }
            }
            "--read-repair" => {
                cfg.read_repair = match value.as_str() {
                    "off" => ReadRepair::Off,
                    "async" => ReadRepair::Async,
                    "blocking" => ReadRepair::Blocking,
                    _ => usage(),
                }
            }
            "--timeout-ms" => cfg.timeout_ms = num(&value).clamp(1, 60_000),
            "--seed" => cfg.seed = num(&value),
            _ => usage(),
        }
    }
    let summary = format!(
        "5 replicas (us-east a0 a1 a2, eu-west b0 b1), {}, read repair {}, sloppy quorum {}, hints {}, anti-entropy {}",
        cfg.resolution.as_str(),
        format!("{:?}", cfg.read_repair).to_lowercase(),
        cfg.sloppy,
        cfg.hints,
        cfg.anti_entropy_ms.map_or("off".to_string(), |ms| format!("every {ms} ms"))
    );
    let svc = Arc::new(KvService::new(cfg));
    // One JSON line per request on stderr (request id, level, coordinator, outcome, status).
    svc.log_to_stderr(true);
    let server = Server::start(&addr, svc.handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    println!(
        "kv service listening on http://{} ({summary})",
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
