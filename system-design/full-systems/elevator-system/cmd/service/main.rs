//! The elevator group controller as a program: one 40-floor building with
//! eight cars, a primary and a standby controller, and the HTTP API.
//!
//! ```text
//! cargo run --bin elevator-service -- --addr 127.0.0.1:18141
//! curl -X POST -H 'Idempotency-Key: k1' -d '{"from":0,"to":17}' http://127.0.0.1:18141/v1/destination-requests
//! curl http://127.0.0.1:18141/v1/destination-requests/dr-000001
//! curl http://127.0.0.1:18141/v1/status
//! curl http://127.0.0.1:18141/metrics
//! ```
//!
//! Flags: `--addr HOST:PORT`, `--speed N` (virtual seconds per real
//! second, default 10; 0 stops the clock), `--unfenced` (cars accept
//! commands from a deposed controller).
//!
//! Author: Animesh Kumar Dubey

use elevator_system::http::Server;
use elevator_system::server::{Service, ServiceConfig};
use std::sync::Arc;

fn usage() -> ! {
    eprintln!("usage: elevator-service [--addr HOST:PORT] [--speed N] [--unfenced]");
    std::process::exit(2)
}

fn main() {
    let mut addr = "127.0.0.1:18141".to_string();
    let mut cfg = ServiceConfig::default();
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        if flag == "--unfenced" {
            cfg.sim.fencing = false;
            continue;
        }
        let value = args.next().unwrap_or_else(|| usage());
        match flag.as_str() {
            "--addr" => addr = value,
            "--speed" => {
                cfg.speed = value
                    .parse()
                    .ok()
                    .filter(|s: &f64| (0.0..=200.0).contains(s))
                    .unwrap_or_else(|| usage())
            }
            _ => usage(),
        }
    }
    let summary = format!(
        "{} floors, {} cars, destination dispatch, clock x{}{}",
        cfg.sim.floors,
        cfg.sim.cars,
        cfg.speed,
        if cfg.sim.fencing {
            ""
        } else {
            ", commands NOT fenced"
        }
    );
    let svc = Arc::new(Service::new(cfg));
    // One JSON line per request, delivery, failover and operator action.
    svc.log_to_stderr(true);
    let _clock = svc.spawn_clock();
    let server = Server::start_with(&addr, svc.clone().handler(), svc.clone().refuser())
        .unwrap_or_else(|e| {
            eprintln!("cannot listen on {addr}: {e}");
            std::process::exit(1)
        });
    println!(
        "elevator-service listening on http://{} ({summary})",
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
