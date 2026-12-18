//! `make load-test`: the deterministic day on the virtual clock, then a
//! short real HTTP run.
//!
//! ```text
//! cargo run --example loadtest              # both parts
//! cargo run --example loadtest -- --sim     # only the simulation
//! cargo run --example loadtest -- --http    # only the HTTP run
//! ```
//!
//! The simulation's numbers are the ones in
//! `tests/regression/golden/loadtest.json` (a regression test checks
//! them). The HTTP run's timings depend on the machine; its checks do
//! not, and the program exits non-zero if any fails.
//!
//! Author: Animesh Kumar Dubey

use elevator_system::loadtest::{day_table, http_run, HttpRunConfig};
use elevator_system::study::{building, population};

fn simulation() {
    let cfg = building();
    println!(
        "Simulation (virtual clock, deterministic): one working day, {} floors, {} cars, {} people, seed 42.\n",
        cfg.floors,
        cfg.cars,
        population(&cfg)
    );
    println!(
        "{:<22} {:>7} {:>7} {:>8} {:>8} {:>8} {:>7} {:>8} {:>6} {:>9} {:>9} {:>5} {:>9}",
        "config",
        "trips",
        "deliv",
        "wait avg",
        "p95",
        "p99",
        ">60s %",
        "journey",
        "HC5",
        "kWh regen",
        "kWh none",
        "viol",
        "8-9h p95"
    );
    for r in day_table() {
        println!(
            "{:<22} {:>7} {:>7} {:>8.1} {:>8.1} {:>8.1} {:>7.1} {:>8.1} {:>6} {:>9.1} {:>9.1} {:>5} {:>9.1}",
            r.config,
            r.passengers,
            r.delivered,
            r.wait_avg_s,
            r.wait_p95_s,
            r.wait_p99_s,
            r.long_wait_pct,
            r.journey_avg_s,
            r.hc5_peak,
            r.kwh_regen,
            r.kwh_no_regen,
            r.violations,
            r.morning_p95_s
        );
    }
    println!();
}

fn http() -> bool {
    let cfg = HttpRunConfig::default();
    println!(
        "Real HTTP run (machine-dependent timings): {} clients x {} destination requests on 127.0.0.1:0, {}% retried with the same Idempotency-Key, clock x{}; ctl-a crashes after {} requests, car C breaks down after {} and is repaired.",
        cfg.clients,
        cfg.requests_per_client,
        (cfg.retry_share * 100.0).round(),
        cfg.speed,
        cfg.crash_after,
        cfg.breakdown_after
    );
    match http_run(&cfg) {
        Ok(r) => {
            println!("  requests          {} distinct, each delivered exactly once ({} retries got the same id back)", r.requests, r.retries_matched);
            println!(
                "  HTTP calls        {} ({} per s), latency p50 {} ms, p95 {} ms, p99 {} ms",
                r.http_calls, r.calls_per_s, r.latency_ms.0, r.latency_ms.1, r.latency_ms.2
            );
            println!(
                "  passenger wait    p50 {} s, p95 {} s, p99 {} s (virtual)",
                r.wait_s.0, r.wait_s.1, r.wait_s.2
            );
            println!(
                "  run               {} s real, {} s virtual; failovers {}, leader at end {}",
                r.real_s, r.virtual_s, r.failovers, r.leader_at_end
            );
            println!(
                "  OK: every request served exactly once, 0 invariant violations, /metrics agrees"
            );
            true
        }
        Err(e) => {
            eprintln!("  FAILED: {e}");
            false
        }
    }
}

fn main() {
    let arg = std::env::args().nth(1).unwrap_or_default();
    if arg != "--http" {
        simulation();
    }
    if arg != "--sim" && !http() {
        std::process::exit(1);
    }
}
