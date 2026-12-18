//! The payment-ledger service as a program.
//!
//! ```text
//! cargo run --bin ledger-service -- --addr 127.0.0.1:18128
//! curl -X POST localhost:18128/payments -H 'Idempotency-Key: p-1' \
//!      -d '{"payment_id":"p-1","account":"acct-7","amount_cents":500}'
//! curl -X POST 'localhost:18128/admin/faults?lose_ack=1&card_timeout=1&crash_before_commit=1'
//! curl localhost:18128/accounts/acct-7
//! curl localhost:18128/metrics
//! ```
//!
//! Flags: `--addr HOST:PORT` (default `127.0.0.1:18128`), `--partitions N`
//! (default 4), `--consumers N` (sink instances, default 2).
//!
//! Author: Animesh Kumar Dubey

use exactly_once::http::Server;
use exactly_once::server::Service;
use std::sync::Arc;

fn usage() -> ! {
    eprintln!("usage: ledger-service [--addr HOST:PORT] [--partitions N] [--consumers N]");
    std::process::exit(2)
}

fn main() {
    let mut addr = "127.0.0.1:18128".to_string();
    let (mut partitions, mut consumers) = (4u32, 2usize);
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        let value = args.next().unwrap_or_else(|| usage());
        match flag.as_str() {
            "--addr" => addr = value,
            "--partitions" => {
                partitions = value
                    .parse()
                    .ok()
                    .filter(|p| (1..=256).contains(p))
                    .unwrap_or_else(|| usage())
            }
            "--consumers" => {
                consumers = value
                    .parse()
                    .ok()
                    .filter(|c| (1..=64).contains(c))
                    .unwrap_or_else(|| usage())
            }
            _ => usage(),
        }
    }
    let svc = Arc::new(Service::new(partitions, consumers));
    // One JSON line per request on stderr (request id, payment id, outcome, status, duration).
    svc.log_to_stderr(true);
    let server = Server::start(&addr, svc.handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    println!(
        "ledger service listening on http://{} ({partitions} partitions, {consumers} sink instances)",
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
