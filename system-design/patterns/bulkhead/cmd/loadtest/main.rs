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

use bulkhead::loadtest::http_run;
use bulkhead::sim::{fixed_limits, run_standard, PLANNED_BLOCKING, PLANNED_PEAK};

fn ms(us: u64) -> String {
    format!("{:.1}", us as f64 / 1000.0)
}

fn main() {
    let sim_only = std::env::args().any(|a| a == "--sim");
    let (w, reports) = run_standard();
    let l = fixed_limits(&w, PLANNED_PEAK, PLANNED_BLOCKING);
    println!(
        "Simulation (virtual clock, deterministic): {} s, {} workers x {} threads, {} tenants at {} req/s each;",
        w.duration_ms / 1000,
        w.workers,
        w.threads,
        w.tenants,
        w.tenant_rate
    );
    println!(
        "tenant {} adds {} req/s and dependency {} slows to {} ms (mean) from {} s to {} s; deadline {} ms.",
        w.noisy_tenant,
        w.noisy_rate,
        w.deps[w.slow_dep].name,
        w.slow_mean_ms,
        w.noisy_from_ms / 1000,
        w.noisy_to_ms / 1000,
        w.timeout_ms
    );
    println!(
        "Fixed pools per worker (Little's law at {}x normal, Erlang B {}%): A {}, B {}, C {}.\n",
        PLANNED_PEAK,
        PLANNED_BLOCKING * 100.0,
        l[0],
        l[1],
        l[2]
    );
    println!(
        "{:<26} {:>9} {:>8} {:>8} {:>8} {:>9} {:>8} {:>8} {:>9} {:>8}",
        "config",
        "healthy %",
        "p50 ms",
        "p95 ms",
        "p99 ms",
        "rejected",
        "timeouts",
        "retries",
        "affected",
        "slow C %"
    );
    for r in &reports {
        println!(
            "{:<26} {:>9.2} {:>8} {:>8} {:>8} {:>9} {:>8} {:>8} {:>9} {:>8.2}",
            r.name,
            r.healthy_success_pct,
            ms(r.p50_us),
            ms(r.p95_us),
            ms(r.p99_us),
            r.rejected,
            r.timeouts,
            r.retries,
            r.tenants_affected,
            r.slow_dep_success_pct
        );
    }
    println!(
        "\n(healthy = the 99 ordinary tenants' calls to A and B; latency of the successful ones;"
    );
    println!(" affected = ordinary tenants whose healthy-path success fell below 99%)");
    if sim_only {
        return;
    }
    let (clients, per_client) = (8, 500);
    println!(
        "\nReal HTTP run (machine-dependent timings): {clients} clients x {per_client} calls of /call/{{a,b}} on 127.0.0.1:0"
    );
    match http_run(clients, per_client) {
        Ok(r) => {
            println!(
                "{} requests in {} ms = {} req/s; latency p50 {} us, p95 {} us, p99 {} us",
                r.requests, r.elapsed_ms, r.req_per_s, r.p50_us, r.p95_us, r.p99_us
            );
            println!(
                "200: {}, 503: {}, 429: {}, errors: {}; /metrics ok {} rejected {}, in flight after {} -> {}",
                r.ok,
                r.rejected,
                r.tenant_capped,
                r.errors,
                r.metrics_ok,
                r.metrics_rejected,
                r.in_flight_after,
                if r.is_correct() { "OK" } else { "FAILED" }
            );
            if !r.is_correct() {
                std::process::exit(1);
            }
        }
        Err(e) => {
            eprintln!("HTTP run failed: {e}");
            std::process::exit(1);
        }
    }
}
