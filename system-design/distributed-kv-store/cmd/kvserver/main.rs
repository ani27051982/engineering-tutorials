//! The store as a program: a simulated cluster behind the HTTP front end.
//!
//! ```text
//! cargo run --bin kvserver -- --addr 127.0.0.1:8080 --nodes a,b,c,d,e --n 3 --r 2 --w 2
//! curl -X PUT --data 'Ada' http://127.0.0.1:8080/kv/user:1
//! curl -i http://127.0.0.1:8080/kv/user:1          # note the X-Context header
//! curl -X POST http://127.0.0.1:8080/admin/fail/b   # then write again and watch the hints
//! ```
//!
//! Author: Animesh Kumar Dubey

use kvstore::cluster::{Cluster, Config};
use kvstore::http::Server;
use kvstore::server::KvService;
use std::sync::Arc;

fn main() {
    let mut addr = "127.0.0.1:8080".to_string();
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
            _ => usage(),
        }
    }
    let names: Vec<&str> = nodes.split(',').map(str::trim).collect();
    let cluster = Cluster::new(cfg.clone(), &names).unwrap_or_else(|e| {
        eprintln!("{e}");
        std::process::exit(2)
    });
    let server =
        Server::start(&addr, Arc::new(KvService::new(cluster)).handler()).unwrap_or_else(|e| {
            eprintln!("cannot listen on {addr}: {e}");
            std::process::exit(1)
        });
    println!(
        "kvserver: nodes {nodes}, N={} R={} W={}, listening on http://{}",
        cfg.n,
        cfg.r,
        cfg.w,
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}

fn usage() -> ! {
    eprintln!("usage: kvserver [--addr HOST:PORT] [--nodes a,b,c,d,e] [--n 3] [--r 2] [--w 2]");
    std::process::exit(2)
}
