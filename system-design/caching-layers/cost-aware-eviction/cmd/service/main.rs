//! The cache service as a program.
//!
//! ```text
//! cargo run --bin eviction-service -- --addr 127.0.0.1:18154 --policy s3-fifo
//! curl -i 'http://127.0.0.1:18154/items/42'
//! curl 'http://127.0.0.1:18154/metrics'
//! ```
//!
//! Flags: `--addr HOST:PORT`, `--policy lru|w-tinylfu|sieve|s3-fifo|gdsf`,
//! `--memory-bytes N`, `--flash-bytes N` (0: no flash tier),
//! `--flash-admission all|random-P|reject-first|reread`,
//! `--flash-daily-writes N` (bytes per day, 0: no limit) and `--wait-for-db`
//! (database reads take their rebuild cost).
//!
//! Author: Animesh Kumar Dubey

use cost_aware_eviction::flash::Admission;
use cost_aware_eviction::http::Server;
use cost_aware_eviction::policy::PolicyKind;
use cost_aware_eviction::server::{CacheService, ServiceConfig};
use std::sync::Arc;

const USAGE: &str =
    "usage: eviction-service [--addr HOST:PORT] [--policy lru|w-tinylfu|sieve|s3-fifo|gdsf]
       [--memory-bytes N] [--flash-bytes N] [--flash-admission all|random-P|reject-first|reread]
       [--flash-daily-writes N] [--wait-for-db]";

/// Read the flags; `None` if one is unknown or has a bad value.
fn parse(args: &[String]) -> Option<(String, ServiceConfig)> {
    let mut addr = "127.0.0.1:18154".to_string();
    let mut cfg = ServiceConfig::default();
    let mut flash = cfg.flash?;
    let mut args = args.iter();
    while let Some(flag) = args.next() {
        if flag == "--wait-for-db" {
            cfg.wait_for_db = true;
            continue;
        }
        let value = args.next()?;
        match flag.as_str() {
            "--addr" => addr = value.clone(),
            "--policy" => cfg.policy = PolicyKind::parse(value)?,
            "--memory-bytes" => cfg.memory_bytes = value.parse().ok()?,
            "--flash-bytes" => flash.capacity = value.parse().ok()?,
            "--flash-admission" => flash.admission = Admission::parse(value)?,
            "--flash-daily-writes" => {
                flash.budget_per_day = Some(value.parse().ok()?).filter(|&n| n > 0);
            }
            _ => return None,
        }
    }
    cfg.flash = (flash.capacity > 0).then_some(flash);
    Some((addr, cfg))
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let Some((addr, cfg)) = parse(&args) else {
        eprintln!("{USAGE}");
        std::process::exit(2);
    };
    let service = Arc::new(CacheService::new(&cfg));
    service.log_to_stderr();
    let server = Server::start(&addr, service.handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    let flash = cfg.flash.map_or("no flash tier".into(), |f| {
        format!("{} bytes of simulated flash", f.capacity)
    });
    println!(
        "eviction service listening on http://{} ({}, {} bytes of memory, {flash})",
        server.addr(),
        cfg.policy.as_str(),
        cfg.memory_bytes
    );
    loop {
        std::thread::park(); // serve until the process is stopped
    }
}
