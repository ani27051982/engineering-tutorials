//! The ID service as a program.
//!
//! ```text
//! cargo run --bin idserver -- --addr 127.0.0.1:18004 --datacenter 1 --worker 7
//! curl 'http://127.0.0.1:18004/snowflake?count=3'
//! curl 'http://127.0.0.1:18004/metrics'
//! ```
//!
//! Every instance in a fleet needs its own (datacenter, worker) pair; giving
//! two instances the same pair makes them issue the same Snowflake IDs, and
//! nothing here notices (leases, [`idgen::lease`], are what prevents it).
//!
//! `--tickets DIR` is where the two ticket servers keep their counters, so
//! that `/ticket` never repeats a number after a restart. Instances on one
//! machine may share the folder. Instances on different machines each have
//! their own, so their tickets overlap: a real fleet talks to one pair of
//! databases.
//!
//! Author: Animesh Kumar Dubey

use idgen::clock::SystemClock;
use idgen::http::Server;
use idgen::rng::{OsRng, Rng};
use idgen::server::{IdService, ServiceConfig};
use idgen::snowflake::TUTORIAL_EPOCH_MS;
use idgen::ticket::TicketPair;
use std::path::Path;
use std::sync::Arc;

fn main() {
    let mut addr = "127.0.0.1:18004".to_string();
    let (mut datacenter, mut worker) = (0u64, 0u64);
    let mut tickets = "ticket-data".to_string();
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        let value = args.next().unwrap_or_default();
        match flag.as_str() {
            "--addr" => addr = value,
            "--datacenter" => datacenter = value.parse().unwrap_or_else(|_| usage()),
            "--worker" => worker = value.parse().unwrap_or_else(|_| usage()),
            "--tickets" if !value.is_empty() => tickets = value,
            _ => usage(),
        }
    }
    let service = IdService::new(ServiceConfig {
        clock: Arc::new(SystemClock),
        rng: Box::new(|| Box::new(OsRng::open().expect("open /dev/urandom")) as Box<dyn Rng>),
        epoch_ms: TUTORIAL_EPOCH_MS,
        datacenter,
        worker,
        segment_size: 1000,
    })
    .unwrap_or_else(|e| {
        eprintln!("{e}");
        std::process::exit(2)
    });
    let pair = TicketPair::open(Path::new(&tickets)).unwrap_or_else(|e| {
        eprintln!("cannot keep the ticket counters in {tickets}: {e}");
        std::process::exit(1)
    });
    let service = service.with_tickets(pair);
    // One JSON line per request on stderr (request id, path, status, duration).
    service.log_to_stderr(true);
    let server = Server::start(&addr, Arc::new(service).handler()).unwrap_or_else(|e| {
        eprintln!("cannot listen on {addr}: {e}");
        std::process::exit(1)
    });
    println!(
        "idserver (datacenter {datacenter}, worker {worker}) listening on http://{}",
        server.local_addr()
    );
    loop {
        std::thread::park(); // serve until the process is killed
    }
}

fn usage() -> ! {
    eprintln!(
        "usage: idserver [--addr HOST:PORT] [--datacenter 0..31] [--worker 0..31] [--tickets DIR]"
    );
    std::process::exit(2)
}
