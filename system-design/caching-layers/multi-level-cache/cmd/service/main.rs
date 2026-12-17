//! The multi-level cache service as a program.
//!
//! ```text
//! cargo run --bin cache-service -- --addr 127.0.0.1:18113
//! cargo run --bin cache-service -- --addr 127.0.0.1:18113 --instances 8 --l1-policy lru --l1-ttl-ms 5000
//! curl 'http://127.0.0.1:18113/items/42?instance=0'
//! curl -X PUT --data 'new value' 'http://127.0.0.1:18113/items/42?instance=1'
//! curl 'http://127.0.0.1:18113/metrics'
//! ```
//!
//! Flags: `--addr HOST:PORT`, `--instances N` (application instances, each
//! with its own L1), `--l1-capacity N`, `--l1-policy lru|slru|w-tinylfu`,
//! `--l1-ttl-ms N`, `--l2-nodes N`, `--l2-replicas N`, `--db-latency-ms N`
//! (a real delay on every database query), `--no-coalesce`,
//! `--no-invalidation`.
//!
//! Author: Animesh Kumar Dubey

use multi_level_cache::http::Server;
use multi_level_cache::l1::Policy;
use multi_level_cache::server::{default_fleet, CacheService};
use std::sync::Arc;

fn usage() -> ! {
    eprintln!(
        "usage: cache-service [--addr HOST:PORT] [--instances N] [--l1-capacity N] [--l1-policy lru|slru|w-tinylfu]\n                     [--l1-ttl-ms N] [--l2-nodes N] [--l2-replicas N] [--db-latency-ms N] [--no-coalesce] [--no-invalidation]"
    );
    std::process::exit(2)
}

fn num(v: &str) -> u64 {
    v.parse().unwrap_or_else(|_| usage())
}

fn main() {
    let mut addr = "127.0.0.1:18113".to_string();
    let mut cfg = default_fleet();
    let mut db_latency_ms = 0;
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        match flag.as_str() {
            "--no-coalesce" => {
                cfg.coalesce = false;
                continue;
            }
            "--no-invalidation" => {
                cfg.invalidate = false;
                continue;
            }
            _ => {}
        }
        let value = args.next().unwrap_or_else(|| usage());
        let l1 = cfg.l1.as_mut().expect("default fleet has an L1");
        match flag.as_str() {
            "--addr" => addr = value,
            "--instances" => cfg.instances = (num(&value) as usize).clamp(1, 64),
            "--l1-capacity" => l1.capacity = (num(&value) as usize).max(1),
            "--l1-ttl-ms" => l1.ttl_ms = num(&value).max(1),
            "--l1-policy" => {
                l1.policy = match value.as_str() {
                    "lru" => Policy::Lru,
                    "slru" => Policy::Slru,
                    "w-tinylfu" => Policy::WTinyLfu,
                    _ => usage(),
                }
            }
            "--l2-nodes" => cfg.l2.nodes = (num(&value) as usize).clamp(1, 64),
            "--l2-replicas" => cfg.l2.replicas = (num(&value) as usize).max(1),
            "--db-latency-ms" => db_latency_ms = num(&value),
            _ => usage(),
        }
    }
    let summary = format!(
        "{} instances, L1 {} x {} entries (TTL {} ms), L2 {} nodes x {} copies",
        cfg.instances,
        cfg.l1.as_ref().map_or("none", |l| l.policy.as_str()),
        cfg.l1.as_ref().map_or(0, |l| l.capacity),
        cfg.l1.as_ref().map_or(0, |l| l.ttl_ms),
        cfg.l2.nodes,
        cfg.l2.replicas
    );
    let svc = Arc::new(CacheService::new(cfg));
    svc.fleet().set_db_latency_ms(db_latency_ms);
    // One JSON line per request on stderr (request id, instance, source, status, duration).
    svc.log_to_stderr(true);
    let server = Server::start(&addr, svc.handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    println!(
        "multi-level cache service listening on http://{} ({summary})",
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
