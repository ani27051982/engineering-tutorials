//! `make load-test`: the deterministic cluster simulation, the storage
//! engine benchmark, then a short real HTTP run.
//!
//! ```text
//! cargo run --example loadtest              # all three parts
//! cargo run --example loadtest -- --sim     # only the deterministic parts
//! ```
//!
//! The deterministic numbers are the ones in
//! `tests/regression/golden/loadtest.json` (a regression test checks
//! them). The HTTP run's timings depend on the machine; only its
//! correctness is checked here, and the program exits non-zero if it fails.
//!
//! Author: Animesh Kumar Dubey

use kvstore::loadsim::{
    http_run, simulate, standard_configs, standard_network, standard_storage_benches,
    standard_workload, storage_bench,
};

fn ms(us: u64) -> String {
    if us >= 10_000 {
        format!("{:.1} ms", us as f64 / 1_000.0)
    } else {
        format!("{:.2} ms", us as f64 / 1_000.0)
    }
}

fn x(v: u64) -> String {
    format!("{:.2}x", v as f64 / 100.0)
}

fn main() {
    let sim_only = std::env::args().any(|a| a == "--sim");
    let w = standard_workload();
    let n = standard_network();
    println!(
        "Cluster simulation (virtual clock, deterministic): 5 nodes, N = 3, {} s of {} requests/s, {}% reads, {} Zipf keys;",
        w.duration_ms / 1_000,
        w.ops_per_s,
        w.read_pct,
        w.keys
    );
    println!(
        "network {}-{} us one way, {}/1000 spikes of {}-{} ms, node {} +{} us; node c crashes at 3 s and restarts at 6 s;",
        n.base_us,
        n.base_us + n.jitter_us,
        n.spike_per_mille,
        n.spike_us / 1_000,
        3 * n.spike_us / 1_000,
        n.slow_node,
        n.slow_extra_us
    );
    println!("phi-accrual detector (threshold 8, heartbeats every 50 ms) drives hinted handoff; 50 ms timeout, one jittered retry.\n");
    println!(
        "{:<16} {:>7} {:>7} {:>8} {:>8} {:>9} {:>9} {:>9} {:>9} {:>9} {:>6} {:>6} {:>7}",
        "R / W",
        "ok/s",
        "errors",
        "stale",
        "read p50",
        "read p95",
        "read p99",
        "write p50",
        "write p99",
        "detect",
        "hints",
        "lost",
        "conv."
    );
    let mut bad = false;
    for c in standard_configs() {
        let r = simulate(&c);
        println!(
            "{:<16} {:>7} {:>6.2}% {:>7.2}% {:>8} {:>9} {:>9} {:>9} {:>9} {:>6} ms {:>6} {:>6} {:>7}",
            r.name,
            r.ok_per_s,
            r.error_rate() * 100.0,
            r.stale_rate() * 100.0,
            ms(r.read_p50_us),
            ms(r.read_p95_us),
            ms(r.read_p99_us),
            ms(r.write_p50_us),
            ms(r.write_p99_us),
            r.detection_ms,
            r.hints_delivered,
            r.lost_copies,
            if r.converged { "yes" } else { "NO" }
        );
        bad |= !r.converged;
    }
    println!("\nStorage engine (one node, deterministic): 20,000 writes (10% deletes) of 64-byte values over 2,000 Zipf keys, 5 s grace, then 5,000 lookups.\n");
    println!(
        "{:<32} {:>10} {:>11} {:>10} {:>12} {:>10} {:>11} {:>10} {:>12}",
        "compaction",
        "write amp",
        "w/o WAL",
        "read amp",
        "tables/get",
        "space amp",
        "compactions",
        "purged",
        "tables/level"
    );
    for b in standard_storage_benches() {
        let r = storage_bench(&b);
        println!(
            "{:<32} {:>10} {:>11} {:>10} {:>12} {:>10} {:>11} {:>10} {:>12}",
            r.name,
            x(r.write_amp_x100),
            x(r.table_write_amp_x100),
            x(r.read_amp_x100),
            x(r.tables_checked_x100),
            x(r.space_amp_x100),
            r.compactions,
            r.tombstones_purged,
            format!("{:?}", r.tables_per_level)
        );
    }
    if sim_only {
        std::process::exit(i32::from(bad));
    }
    let (clients, pairs) = (8, 250);
    println!("\nReal HTTP run (machine-dependent timings): {clients} clients x {pairs} PUT+GET pairs on their own keys, 127.0.0.1:0, N 3 R 2 W 2");
    match http_run(clients, pairs) {
        Ok(r) => {
            println!(
                "{} requests in {} ms = {} req/s; latency p50 {} us, p95 {} us, p99 {} us",
                r.requests, r.elapsed_ms, r.req_per_s, r.p50_us, r.p95_us, r.p99_us
            );
            println!(
                "errors {}, reads that missed the client's own write {}, /metrics 200s on /kv/ {} -> {}",
                r.errors,
                r.wrong_values,
                r.metrics_ok,
                if r.is_correct() { "OK" } else { "FAILED" }
            );
            bad |= !r.is_correct();
        }
        Err(e) => {
            eprintln!("HTTP run failed: {e}");
            bad = true;
        }
    }
    std::process::exit(i32::from(bad));
}
