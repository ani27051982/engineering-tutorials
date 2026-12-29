//! The partitioned key-value service as a program: four storage nodes, a
//! placement driver and a gateway in one process, with the rebalancer
//! running in the background.
//!
//! ```text
//! cargo run --bin kv-service -- --addr 127.0.0.1:18135
//! curl -X PUT --data 'hello' http://127.0.0.1:18135/kv/user:42
//! curl http://127.0.0.1:18135/kv/user:42
//! curl -X POST 'http://127.0.0.1:18135/admin/nodes?id=5'
//! curl http://127.0.0.1:18135/rebalance
//! curl http://127.0.0.1:18135/metrics
//! ```
//!
//! Flags: `--addr HOST:PORT`, `--nodes N` (starting nodes, default 4),
//! `--partitions N` (default 64), `--preload N` (keys written at start,
//! default 10000), `--throttle-bytes-per-s N` (copy cap per node, 0 =
//! unthrottled, default 1048576), `--unfenced` (the lost-write bug: the
//! old owner is not told about a flip). A number out of range is refused.
//!
//! Author: Animesh Kumar Dubey

use partitioning_rebalancing::http::Server;
use partitioning_rebalancing::server::{Service, ServiceConfig, MAX_NODES, MAX_THROTTLE};
use std::sync::Arc;

/// More partitions than this are refused: each costs memory, and every plan
/// looks at all of them.
const MAX_PARTITIONS: u64 = 65_536;

fn usage() -> ! {
    eprintln!(
        "usage: kv-service [--addr HOST:PORT] [--nodes N] [--partitions N] [--preload N]\n                  [--throttle-bytes-per-s N] [--unfenced]"
    );
    std::process::exit(2)
}

fn main() {
    let mut addr = "127.0.0.1:18135".to_string();
    let mut cfg = ServiceConfig::default();
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        if flag == "--unfenced" {
            cfg.cluster.fenced = false;
            continue;
        }
        let value = args.next().unwrap_or_else(|| usage());
        let num = |min: u64, max: u64| -> u64 {
            match value.parse() {
                Ok(n) if (min..=max).contains(&n) => n,
                _ => usage(),
            }
        };
        match flag.as_str() {
            "--addr" => addr = value.clone(),
            "--nodes" => cfg.nodes = num(1, MAX_NODES as u64) as u32,
            "--partitions" => cfg.cluster.partitions = num(1, MAX_PARTITIONS) as u32,
            "--preload" => cfg.preload_keys = num(0, u64::MAX),
            "--throttle-bytes-per-s" => {
                let b = num(0, MAX_THROTTLE);
                cfg.rebalance.bytes_per_s = if b == 0 { None } else { Some(b) };
            }
            _ => usage(),
        }
    }
    let summary = format!(
        "{} nodes, {} partitions, replication {}, {} preloaded keys, throttle {}{}",
        cfg.nodes,
        cfg.cluster.partitions,
        cfg.cluster.replication,
        cfg.preload_keys,
        cfg.rebalance
            .bytes_per_s
            .map_or("off".to_string(), |b| format!("{b} B/s per node")),
        if cfg.cluster.fenced {
            ""
        } else {
            ", flips NOT fenced"
        }
    );
    let svc = Arc::new(Service::new(cfg).unwrap_or_else(|e| {
        eprintln!("bad configuration: {e}");
        std::process::exit(2)
    }));
    // One JSON line per request and per rebalance step on stderr.
    svc.log_to_stderr(true);
    let _background = svc.spawn_background();
    let server = Server::start_with(&addr, svc.clone().handler(), svc.clone().refusal_handler())
        .unwrap_or_else(|e| {
            eprintln!("cannot listen on {addr}: {e}");
            std::process::exit(1)
        });
    println!(
        "kv-service listening on http://{} ({summary})",
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
