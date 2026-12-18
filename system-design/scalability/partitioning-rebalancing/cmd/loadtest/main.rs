//! `make load-test`: the deterministic cluster simulation, then a short
//! real HTTP run.
//!
//! ```text
//! cargo run --example loadtest              # both parts
//! cargo run --example loadtest -- --sim     # only the simulation
//! cargo run --example loadtest -- --http    # only the HTTP run
//! ```
//!
//! The simulation's numbers are the ones in
//! `tests/regression/golden/loadtest.json` (a regression test checks them).
//! The HTTP run's timings depend on the machine; only its correctness is
//! checked here, and the program exits non-zero if it fails.
//!
//! Author: Animesh Kumar Dubey

use partitioning_rebalancing::loadtest::{http_run, HttpRunConfig};
use partitioning_rebalancing::sim::run_standard;

fn ms(us: u64) -> String {
    format!("{:.1}", us as f64 / 1000.0)
}

fn simulation() {
    let (w, reports) = run_standard();
    println!(
        "Simulation (virtual clock, deterministic): {} s at {} req/s, {} keys of {} KiB, {}% writes, {} nodes, {} partitions, replication {};",
        w.duration_ms / 1000,
        w.rate_per_s,
        w.keys,
        w.value_bytes / 1024,
        (w.write_share * 100.0).round(),
        w.nodes,
        w.partitions,
        w.replication
    );
    println!(
        "node n{} joins at {} s, node n{} crashes at {} s; deadline {} ms, {} attempts per request.\n",
        w.nodes + 1,
        w.add_node_at_ms / 1000,
        w.kill_node,
        w.kill_node_at_ms / 1000,
        w.deadline_ms,
        w.max_attempts
    );
    println!(
        "{:<34} {:>7} {:>7} {:>7} {:>9} {:>8} {:>8} {:>9} {:>9} {:>8} {:>6}",
        "config",
        "err %",
        "p50 ms",
        "p99 ms",
        "p99 add",
        "add mov",
        "add s",
        "fail mov",
        "recover s",
        "freeze",
        "lost"
    );
    for r in &reports {
        println!(
            "{:<34} {:>7.3} {:>7} {:>7} {:>9} {:>8} {:>8.1} {:>9} {:>9.1} {:>8} {:>6}",
            r.name,
            r.error_pct,
            ms(r.p50_us),
            ms(r.p99_us),
            ms(r.p99_add_us),
            r.add_moves,
            r.add_rebalance_s,
            r.failure_moves,
            r.failure_recovery_s,
            ms(r.max_freeze_us),
            r.lost_writes
        );
    }
    println!("\n(p99 add = p99 while the join's moves ran; freeze = longest write freeze in ms;");
    println!(" lost = keys whose last acknowledged write is gone at the end; errors are the crash's seconds)");
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let sim_only = args.iter().any(|a| a == "--sim");
    let http_only = args.iter().any(|a| a == "--http");
    if !http_only {
        simulation();
    }
    if sim_only {
        return;
    }
    let cfg = HttpRunConfig::default();
    println!(
        "\nReal HTTP run (machine-dependent timings): {} smart clients x {} ops on 127.0.0.1:0, {} preloaded keys;",
        cfg.clients, cfg.ops_per_client, cfg.preload_keys
    );
    println!(
        "node n5 added after a third of the ops, moves throttled to {} KiB/s per node.",
        cfg.throttle_bytes_per_s / 1024
    );
    match http_run(&cfg) {
        Ok(r) => {
            println!(
                "{} ops ({} HTTP requests) in {} ms = {} ops/s; latency p50 {} us, p95 {} us, p99 {} us",
                r.ops, r.requests, r.elapsed_ms, r.ops_per_s, r.all_us.0, r.all_us.1, r.all_us.2
            );
            println!(
                "during the rebalance ({} ops over {} ms): p50 {} us, p95 {} us, p99 {} us",
                r.during_ops, r.rebalance_ms, r.during_us.0, r.during_us.1, r.during_us.2
            );
            println!(
                "moves {} ({} KiB), n5 holds {} replicas, longest freeze {} ms; MOVED {}, TRY_AGAIN {}, UNAVAILABLE {}",
                r.moves,
                r.bytes_moved / 1024,
                r.new_node_partitions,
                r.freeze_ms_max,
                r.moved,
                r.try_again,
                r.unavailable
            );
            println!(
                "errors {}, stale reads {}, lost writes {} of {} keys, /metrics mismatches {}/{}/{} -> {}",
                r.errors,
                r.stale_reads,
                r.lost_writes,
                r.keys_checked,
                r.metrics_put_mismatch,
                r.metrics_get_mismatch,
                r.metrics_moved_mismatch,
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
