//! The store as a program: a simulated cluster behind the HTTP front end.
//!
//! ```text
//! cargo run --bin kvserver -- --addr 127.0.0.1:18009 --nodes a,b,c,d,e --n 3 --r 2 --w 2
//! curl -X PUT --data 'Ada' http://127.0.0.1:18009/kv/user:1
//! curl -i http://127.0.0.1:18009/kv/user:1          # note the X-Context header
//! curl -X POST http://127.0.0.1:18009/admin/fail/b   # then write again and watch the hints
//! curl 'http://127.0.0.1:18009/kv/user:1?consistency=all'   # 503 while b is down
//! curl http://127.0.0.1:18009/metrics
//! ```
//!
//! `--compaction leveled` switches every node's storage engine from
//! size-tiered to leveled compaction. One JSON log line per request goes
//! to stderr.
//!
//! Author: Animesh Kumar Dubey

use kvstore::cluster::{Cluster, Config};
use kvstore::engine::Compaction;
use kvstore::http::Server;
use kvstore::server::KvService;
use std::sync::Arc;

fn main() {
    let mut addr = "127.0.0.1:18009".to_string();
    let mut nodes = "a,b,c,d,e".to_string();
    let mut cfg = Config::default();
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        let value = args.next().unwrap_or_default();
        let num = || value.parse::<usize>().unwrap_or_else(|_| usage());
        match flag.as_str() {
            "--addr" => addr = value.clone(),
            "--nodes" => nodes = value.clone(),
            "--n" => cfg.n = num(),
            "--r" => cfg.r = num(),
            "--w" => cfg.w = num(),
            "--compaction" => {
                cfg.storage.compaction = match value.as_str() {
                    "size-tiered" => Compaction::SIZE_TIERED,
                    "leveled" => Compaction::Leveled {
                        l0_trigger: 4,
                        base_bytes: 64 * 1024,
                        fanout: 10,
                        table_bytes: 16 * 1024,
                    },
                    _ => usage(),
                }
            }
            _ => usage(),
        }
    }
    let names: Vec<&str> = nodes.split(',').map(str::trim).collect();
    let cluster = Cluster::new(cfg.clone(), &names).unwrap_or_else(|e| {
        eprintln!("{e}");
        std::process::exit(2)
    });
    let service = Arc::new(KvService::new(cluster));
    service.log_to_stderr(true);
    let server = Server::start(&addr, service.handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    println!(
        "kvserver: nodes {nodes}, N={} R={} W={}, {} compaction, listening on http://{}",
        cfg.n,
        cfg.r,
        cfg.w,
        cfg.storage.compaction.name(),
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}

fn usage() -> ! {
    eprintln!(
        "usage: kvserver [--addr HOST:PORT] [--nodes a,b,c,d,e] [--n 3] [--r 2] [--w 2] [--compaction size-tiered|leveled]"
    );
    std::process::exit(2)
}
