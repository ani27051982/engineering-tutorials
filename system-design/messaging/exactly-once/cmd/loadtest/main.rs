//! `make load-test`: the deterministic simulation (every strategy under one
//! fault schedule, then the sweeps), then a short real HTTP run.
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

use exactly_once::ledger::INBOX_ENTRY_BYTES;
use exactly_once::loadtest::http_run;
use exactly_once::sim::{
    inbox_bytes, partition_sweep, run_standard, txn_interval_sweep, window_sweep,
};

fn ms(us: u64) -> String {
    format!("{:.1}", us as f64 / 1000.0)
}

fn main() {
    let sim_only = std::env::args().any(|a| a == "--sim");
    let (w, reports) = run_standard();
    let f = &w.faults;
    println!(
        "Simulation (virtual clock, deterministic, seed {}): {} s at {} payments/s over {} partitions, {} sink instances;",
        w.seed, w.duration_ms / 1000, w.rate_per_s, w.partitions, w.sink_instances
    );
    println!(
        "{}% of produce requests and {}% of acks lost, {}% of card responses lost, {}% of payments resubmitted by the client.",
        w.request_loss * 100.0, w.ack_loss * 100.0, w.card_loss * 100.0, w.client_resubmit * 100.0
    );
    println!(
        "Faults: zombie producer at {} ms, broker failover at {} ms, processor crash at {} ms, sink crash at {} ms, sink pause (rebalance) at {} ms.\n",
        f.zombie_at.unwrap_or(0), f.failover_at.map(|x| x.0).unwrap_or(0),
        f.processor_crash_at.unwrap_or(0), f.sink_crash_at.unwrap_or(0), f.sink_pause_at.unwrap_or(0)
    );
    println!(
        "{:<34} {:>6} {:>6} {:>8} {:>7} {:>7} {:>8} {:>6}",
        "strategy", "lost", "dups", "2x card", "p50 ms", "p95 ms", "p99 ms", "ops/pay"
    );
    for r in &reports {
        println!(
            "{:<34} {:>6} {:>6} {:>8} {:>7} {:>7} {:>8} {:>6.2}",
            r.name,
            r.losses,
            r.duplicates,
            r.double_charges,
            ms(r.p50_us),
            ms(r.p95_us),
            ms(r.p99_us),
            r.ops_per_payment
        );
    }
    println!("\nDedupe window (inbox per partition) vs duplicates and memory:");
    for (win, r) in window_sweep(
        &w,
        &[Some(16), Some(64), Some(256), Some(1024), Some(4096), None],
    ) {
        println!(
            "  window {:>9}: {:>5} duplicates, peak {:>6} rows = {:>8} bytes",
            win.map(|n| n.to_string())
                .unwrap_or_else(|| "unbounded".into()),
            r.duplicates,
            r.inbox_peak_rows,
            r.inbox_peak_rows * INBOX_ENTRY_BYTES
        );
    }
    println!("\nTransaction interval (end to end):");
    for (t, r) in txn_interval_sweep(&w, &[10, 100, 1000]) {
        println!(
            "  every {:>4} ms: p50 {:>7} ms, p99 {:>7} ms, {:.2} ops/payment, {} markers",
            t,
            ms(r.p50_us),
            ms(r.p99_us),
            r.ops_per_payment,
            r.markers
        );
    }
    println!("\nPartitions at 4000 payments/s, 400 us per apply (end to end):");
    for (n, hot, r) in partition_sweep(&w, 4_000.0, 400, &[(1, 0.0), (4, 0.0), (16, 0.0), (4, 0.5)])
    {
        println!(
            "  {:>2} partitions, hot share {:.1}: p50 {:>7} ms, p99 {:>7} ms, hottest partition {:>6.1}% loaded, {} not applied by the end",
            n, hot, ms(r.p50_us), ms(r.p99_us), r.hottest_partition_load_pct, r.losses
        );
    }
    println!(
        "\nInbox size = rate x window x {INBOX_ENTRY_BYTES} B: 2,000/s x 24 h = {:.1} GiB; 200,000/s x 24 h = {:.1} GiB",
        inbox_bytes(2_000.0, 86_400.0) as f64 / (1u64 << 30) as f64,
        inbox_bytes(200_000.0, 86_400.0) as f64 / (1u64 << 30) as f64
    );
    if sim_only {
        return;
    }
    let (clients, per_client, faults) = (8, 300, 25);
    println!(
        "\nReal HTTP run (machine-dependent timings): {clients} clients x {per_client} payments on 127.0.0.1:0, every 10th retried with its key, every 25th resent under a new key, {faults} of each fault armed, one failover"
    );
    match http_run(clients, per_client, faults) {
        Ok(r) => {
            println!(
                "{} requests in {} ms = {} req/s; latency p50 {} us, p95 {} us, p99 {} us",
                r.requests, r.elapsed_ms, r.req_per_s, r.p50_us, r.p95_us, r.p99_us
            );
            println!(
                "201: {}, replayed: {}, already applied: {}, errors: {}; ledger {} = card {} = expected {} cents; caught api_key {} broker_sequence {} inbox {} card_key {} -> {}",
                r.created, r.replayed, r.already_applied, r.errors,
                r.ledger_cents, r.card_cents, r.expected_cents,
                r.caught[0], r.caught[1], r.caught[2], r.caught[3],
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
