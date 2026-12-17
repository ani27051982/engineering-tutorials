//! `make load-test`: the deterministic fleet simulation, then a short real
//! HTTP run.
//!
//! ```text
//! cargo run --example loadtest              # both parts
//! cargo run --example loadtest -- --sim     # only the simulation
//! ```
//!
//! The simulation's numbers are the ones in
//! `tests/regression/golden/loadtest.json` (a regression test checks them).
//! The HTTP run's timings depend on the machine; only its correctness is
//! checked here, and the program exits non-zero if it fails.
//!
//! Author: Animesh Kumar Dubey

use idgen::loadsim::{http_run, simulate, standard_configs, standard_workload};
use idgen::node::Layout;

fn main() {
    let sim_only = std::env::args().any(|a| a == "--sim");
    let w = standard_workload();
    println!(
        "Simulation (virtual clock, deterministic): {} ms, {} IDs/ms base, bursts of {} IDs/ms for {} ms every {} ms,",
        w.duration_ms, w.base_ids_per_ms, w.burst_ids_per_ms, w.burst_len_ms, w.burst_every_ms
    );
    println!(
        "{} IDs per request, {}% from one hot client; layout 41/5/9/8 ({} IDs per ms per node); clock steps: node 0 back 5 ms at 700 ms, last node back 30 ms at 1,300 ms.\n",
        w.ids_per_request,
        w.hot_client_pct,
        Layout::WIDE_FLEET.ids_per_ms()
    );
    println!(
        "{:<26} {:>9} {:>9} {:>8} {:>7} {:>8} {:>9} {:>8} {:>8} {:>9} {:>5} {:>6}",
        "config",
        "IDs/s",
        "peak/s",
        "errors",
        "retry",
        "waits",
        "p50 us",
        "p95 us",
        "p99 us",
        "lag ms",
        "k",
        "dups"
    );
    let mut bad = false;
    for c in standard_configs() {
        let r = simulate(&c);
        println!(
            "{:<26} {:>9} {:>9} {:>7.2}% {:>7} {:>8} {:>9} {:>8} {:>8} {:>9} {:>5} {:>6}",
            r.name,
            r.ids_per_s,
            r.peak_ids_per_s,
            r.error_rate() * 100.0,
            r.retries,
            r.exhaustion_waits,
            r.p50_us,
            r.p95_us,
            r.p99_us,
            r.ksort.max_lag_ms,
            r.ksort.max_displacement,
            r.duplicates
        );
        bad |= r.duplicates != 0;
    }
    if sim_only {
        std::process::exit(i32::from(bad));
    }
    let (clients, per_client, count) = (8, 500, 10);
    println!("\nReal HTTP run (machine-dependent timings): {clients} clients x {per_client} requests of /snowflake?count={count} on 127.0.0.1:0");
    match http_run(clients, per_client, count) {
        Ok(r) => {
            println!(
                "{} requests in {} ms = {} req/s; latency p50 {} us, p95 {} us, p99 {} us",
                r.requests, r.elapsed_ms, r.req_per_s, r.p50_us, r.p95_us, r.p99_us
            );
            println!(
                "errors {}, IDs {} ({} distinct), /metrics idgen_ids_issued_total {} -> {}",
                r.errors,
                r.ids,
                r.unique_ids,
                r.metrics_ids,
                if r.is_correct(count) { "OK" } else { "FAILED" }
            );
            bad |= !r.is_correct(count);
        }
        Err(e) => {
            eprintln!("HTTP run failed: {e}");
            bad = true;
        }
    }
    std::process::exit(i32::from(bad));
}
