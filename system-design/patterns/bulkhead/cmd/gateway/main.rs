//! The bulkhead gateway as a program.
//!
//! ```text
//! cargo run --bin gateway -- --addr 127.0.0.1:18105
//! cargo run --bin gateway -- --addr 127.0.0.1:18105 --limits a=16,b=16,c=8 --adaptive
//! curl 'http://127.0.0.1:18105/call/a?tenant=acme'
//! curl -X POST 'http://127.0.0.1:18105/admin/latency?dep=c&ms=3000'
//! curl 'http://127.0.0.1:18105/metrics'
//! ```
//!
//! Flags: `--addr HOST:PORT`, `--limits a=N,b=N,c=N` (pool sizes),
//! `--latency a=MS,b=MS,c=MS` (simulated dependency latency), `--queue N`
//! (callers allowed to wait per pool), `--max-wait-ms N`, `--tenant-share F`
//! (0 to 1), `--call-timeout-ms N`, `--adaptive` (gradient limits).
//!
//! Author: Animesh Kumar Dubey

use bulkhead::http::Server;
use bulkhead::server::{Gateway, GatewayConfig};
use std::sync::Arc;

fn usage() -> ! {
    eprintln!(
        "usage: gateway [--addr HOST:PORT] [--limits a=N,b=N,c=N] [--latency a=MS,...] [--queue N]\n               [--max-wait-ms N] [--tenant-share F] [--call-timeout-ms N] [--adaptive]"
    );
    std::process::exit(2)
}

fn per_dep(
    cfg: &mut GatewayConfig,
    spec: &str,
    set: impl Fn(&mut bulkhead::server::DepConfig, u64),
) {
    for part in spec.split(',') {
        let (name, v) = part.split_once('=').unwrap_or_else(|| usage());
        let v: u64 = v.parse().unwrap_or_else(|_| usage());
        let dep = cfg
            .deps
            .iter_mut()
            .find(|d| d.name == name)
            .unwrap_or_else(|| usage());
        set(dep, v);
    }
}

fn main() {
    let mut addr = "127.0.0.1:18105".to_string();
    let mut cfg = GatewayConfig::default();
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        if flag == "--adaptive" {
            cfg.adaptive = true;
            continue;
        }
        let value = args.next().unwrap_or_else(|| usage());
        match flag.as_str() {
            "--addr" => addr = value,
            "--limits" => per_dep(&mut cfg, &value, |d, v| d.limit = (v as usize).max(1)),
            "--latency" => per_dep(&mut cfg, &value, |d, v| d.latency_ms = v),
            "--queue" => {
                let q = value.parse().unwrap_or_else(|_| usage());
                for d in &mut cfg.deps {
                    d.max_waiting = q;
                }
            }
            "--max-wait-ms" => cfg.max_wait_ms = value.parse().unwrap_or_else(|_| usage()),
            "--tenant-share" => cfg.tenant_share = value.parse().unwrap_or_else(|_| usage()),
            "--call-timeout-ms" => cfg.call_timeout_ms = value.parse().unwrap_or_else(|_| usage()),
            _ => usage(),
        }
    }
    let summary: Vec<String> = cfg
        .deps
        .iter()
        .map(|d| {
            format!(
                "{}={} (wait {}, {} ms)",
                d.name, d.limit, d.max_waiting, d.latency_ms
            )
        })
        .collect();
    let adaptive = cfg.adaptive;
    let gateway = Arc::new(Gateway::new(cfg));
    // One JSON line per request on stderr (request id, tenant, status, duration).
    gateway.log_to_stderr(true);
    let server = Server::start(&addr, gateway.handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    println!(
        "bulkhead gateway listening on http://{} ({} pools: {})",
        server.local_addr(),
        if adaptive { "adaptive" } else { "fixed" },
        summary.join(", ")
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
