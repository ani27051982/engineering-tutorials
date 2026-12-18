//! The geo service as a program.
//!
//! ```text
//! cargo run --release --bin geo-service -- --addr 127.0.0.1:18125
//! curl -X PUT --data 'hello' 'http://127.0.0.1:18125/kv/user:1:bio?from=europe'
//! curl 'http://127.0.0.1:18125/kv/user:1:bio?from=us'
//! curl -X POST 'http://127.0.0.1:18125/admin/crash?region=us-east'
//! curl 'http://127.0.0.1:18125/metrics'
//! ```
//!
//! Flags: `--addr HOST:PORT`, `--strategy lww|crdt|home`,
//! `--unique local|single-home|majority`, `--clock physical|hybrid`,
//! `--skew-ms REGION=MS` (repeatable), `--anti-entropy-ms N`, `--seed N`.
//!
//! Author: Animesh Kumar Dubey

use multi_region_active_active::geo::{Config, Strategy, UniqueMode};
use multi_region_active_active::hlc::ClockMode;
use multi_region_active_active::http::Server;
use multi_region_active_active::server::GeoService;
use multi_region_active_active::store::{region_index, REGION_NAMES};
use std::sync::Arc;

fn usage() -> ! {
    eprintln!(
        "usage: geo-service [--addr HOST:PORT] [--strategy lww|crdt|home] [--unique local|single-home|majority]\n                   [--clock physical|hybrid] [--skew-ms REGION=MS] [--anti-entropy-ms N] [--seed N]"
    );
    std::process::exit(2)
}

fn num(v: &str) -> u64 {
    v.parse().unwrap_or_else(|_| usage())
}

fn main() {
    let mut addr = "127.0.0.1:18125".to_string();
    let mut cfg = Config::lesson(Strategy::Crdt);
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        let value = args.next().unwrap_or_else(|| usage());
        match flag.as_str() {
            "--addr" => addr = value,
            "--strategy" => cfg.strategy = Strategy::parse(&value).unwrap_or_else(|| usage()),
            "--unique" => cfg.unique = UniqueMode::parse(&value).unwrap_or_else(|| usage()),
            "--clock" => {
                cfg.clock = match value.as_str() {
                    "physical" => ClockMode::Physical,
                    "hybrid" => ClockMode::Hybrid,
                    _ => usage(),
                }
            }
            "--skew-ms" => {
                let (r, ms) = value.split_once('=').unwrap_or_else(|| usage());
                let r = region_index(r).unwrap_or_else(|| usage());
                let ms: i64 = ms.parse().unwrap_or_else(|_| usage());
                cfg.skew_us[r] = ms.clamp(-60_000, 60_000) * 1000;
            }
            "--anti-entropy-ms" => {
                cfg.ae_interval_us = Some(num(&value).clamp(100, 3_600_000) * 1000)
            }
            "--seed" => cfg.seed = num(&value),
            _ => usage(),
        }
    }
    let summary = format!(
        "regions {}, strategy {}, usernames {}, clock {}",
        REGION_NAMES.join(" "),
        cfg.strategy.as_str(),
        cfg.unique.as_str(),
        cfg.clock.as_str()
    );
    let svc = Arc::new(GeoService::new(cfg));
    // One JSON line per request on stderr (request id, client location,
    // serving region, outcome, status).
    svc.log_to_stderr(true);
    let server = Server::start(&addr, svc.handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    println!(
        "geo service listening on http://{} ({summary})",
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
