//! `make load-test`: the deterministic fleet simulation (50 instances on a
//! virtual clock), the L2 node failure runs, then a short real HTTP run.
//!
//! ```text
//! cargo run --example loadtest              # all three parts
//! cargo run --example loadtest -- --sim     # only the simulations
//! ```
//!
//! The simulation numbers are the ones in
//! `tests/regression/golden/loadtest.json` and `l2_failure.json` (a
//! regression test checks them). The HTTP run's timings depend on the
//! machine; only its correctness is checked here, and the program exits
//! non-zero if it fails.
//!
//! Author: Animesh Kumar Dubey

use multi_level_cache::loadtest::http_run;
use multi_level_cache::sim::{run_failure, run_standard, SimReport};

fn ms(us: u64) -> String {
    format!("{:.2}", us as f64 / 1000.0)
}

fn table(reports: &[SimReport]) {
    println!(
        "{:<32} {:>6} {:>6} {:>6} {:>9} {:>7} {:>7} {:>7} {:>7} {:>7} {:>6} {:>8} {:>6}",
        "config",
        "L1 %",
        "L2 %",
        "DB %",
        "L2 req/s",
        "DB q/s",
        "DB max",
        "p50 ms",
        "p95 ms",
        "p99 ms",
        "stale",
        "stale ms",
        "L1 KB"
    );
    for r in reports {
        println!(
            "{:<32} {:>6.2} {:>6.2} {:>6.2} {:>9} {:>7} {:>7} {:>7} {:>7} {:>7} {:>6} {:>8} {:>6}",
            r.name,
            r.l1_hit_pct(),
            r.l2_hit_pct(),
            r.db_read_pct(),
            r.l2_requests_per_sec(),
            r.db_qps(),
            r.db_peak_qps(),
            ms(r.p50_us),
            ms(r.p95_us),
            ms(r.p99_us),
            r.stale_reads,
            r.stale_max_ms,
            r.l1_bytes_per_instance / 1000
        );
    }
}

fn main() {
    let sim_only = std::env::args().any(|a| a == "--sim");
    let (w, reports) = run_standard();
    println!(
        "Simulation (virtual clock, deterministic): {} instances x {} req/s for {} s, Zipf s = {} over {} items,",
        w.instances,
        w.rate_per_instance,
        w.duration_ms / 1000,
        w.zipf_s,
        w.catalog
    );
    println!(
        "{}% crawler reads, {}% missing ids, {}% writes; L1 1,000 entries per instance (TTL 10 s), L2 6 nodes x 15,000, 2 copies.\n",
        w.crawler_share * 100.0,
        w.missing_share * 100.0,
        w.write_share * 100.0
    );
    table(&reports);
    println!("\n(L2 % = hits among the reads that reached L2; DB max = busiest second; stale = reads that");
    println!(
        " returned an older version than one already committed; stale ms = the oldest of them)"
    );

    let (_, failure) = run_failure();
    println!(
        "\nL2 node failure: the node holding the hottest key dies at 6 s, is detected after 0.5 s and comes back empty at 14 s.\n"
    );
    table(&failure);
    println!("\nDatabase reads per second, seconds 4 to 9 (the node dies at 6 s):");
    for r in &failure {
        println!("  {:<32} {:?}", r.name, &r.db_reads_per_s[4..10]);
    }
    if sim_only {
        return;
    }
    let (clients, per_client) = (8, 500);
    println!(
        "\nReal HTTP run (machine-dependent timings): {clients} clients x {per_client} requests on 127.0.0.1:0 (90% hot reads, 5% missing ids, 5% writes)"
    );
    match http_run(clients, per_client) {
        Ok(r) => {
            println!(
                "{} requests in {} ms = {} req/s; latency p50 {} us, p95 {} us, p99 {} us",
                r.requests, r.elapsed_ms, r.req_per_s, r.p50_us, r.p95_us, r.p99_us
            );
            println!(
                "reads {} (200: {}, 404: {}), writes {}, errors {}; /metrics: L1 {} L2 {} DB {} ({:.1}% from L1), invalidations delivered {} -> {}",
                r.reads,
                r.ok,
                r.not_found,
                r.writes,
                r.errors,
                r.metrics_reads[0],
                r.metrics_reads[1],
                r.metrics_reads[2],
                r.l1_pct(),
                r.metrics_delivered,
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
