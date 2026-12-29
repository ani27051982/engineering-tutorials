//! `make load-test`: the deterministic three-region simulation (four
//! configurations through a 20 s us-east outage), capacity planning and
//! the cost of cross-region bandwidth, then a short real HTTP run.
//!
//! ```text
//! cargo run --release --example loadtest              # everything
//! cargo run --release --example loadtest -- --sim     # only the simulation
//! ```
//!
//! The simulation numbers are computed by the same function that writes
//! `tests/regression/golden/loadtest.json` (a regression test checks them).
//! The HTTP run's timings depend on the machine; only its correctness is
//! checked here, and the program exits non-zero if it fails.
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

use multi_region_active_active::loadtest::http_run;
use serde_json::Value;

fn f(v: &Value) -> f64 {
    v.as_f64().unwrap_or(0.0)
}

fn u(v: &Value) -> u64 {
    v.as_u64().unwrap_or(0)
}

fn main() {
    let sim_only = std::env::args().any(|a| a == "--sim");
    let d = scenarios::loadtest();
    let w = &d["workload"];
    println!(
        "Simulation (virtual clock, deterministic): 3 regions, {:.0} req/s for {:.0} s from india {:.0}%, europe {:.0}%, us {:.0}%;",
        f(&w["rate_per_s"]),
        f(&w["duration_ms"]) / 1000.0,
        f(&w["share"][0]) * 100.0,
        f(&w["share"][1]) * 100.0,
        f(&w["share"][2]) * 100.0
    );
    println!(
        "{} users (Zipf {}), {:.0}% roam; mix: read profile {:.0}%, write profile {:.0}%, like a post {:.0}% ({} posts, Zipf {}), read likes {:.0}%;",
        w["users"],
        w["user_zipf_s"],
        f(&w["roam"]) * 100.0,
        f(&w["mix"]["read_profile"]) * 100.0,
        f(&w["mix"]["write_profile"]) * 100.0,
        f(&w["mix"]["like"]) * 100.0,
        w["posts"],
        w["post_zipf_s"],
        f(&w["mix"]["read_likes"]) * 100.0
    );
    println!(
        "us-east crashes at {:.0} s and comes back at {:.0} s. Every client keeps a session token.\n",
        f(&w["outage"]["start_ms"]) / 1000.0,
        f(&w["outage"]["end_ms"]) / 1000.0
    );
    println!(
        "{:<31} {:>7} {:>8} {:>8} {:>7} {:>7} {:>7} {:>8} {:>8} {:>10} {:>4} {:>6} {:>7} {:>7}",
        "configuration",
        "avail %",
        "outage %",
        "us out %",
        "p50 ms",
        "p99 ms",
        "loc p99",
        "rem p50",
        "write p50",
        "lost incr",
        "RYW",
        "shed",
        "lag p99",
        "conv"
    );
    for c in d["configs"].as_array().expect("configs") {
        println!(
            "{:<31} {:>7.2} {:>8.2} {:>8.2} {:>7.2} {:>7.2} {:>7.2} {:>8.2} {:>8.2} {:>10} {:>4} {:>6} {:>7.1} {:>7}",
            c["name"].as_str().unwrap_or("?"),
            f(&c["availability"]["pct"]),
            f(&c["during_outage"]["pct"]),
            f(&c["during_outage_us_clients"]["pct"]),
            f(&c["latency"]["p50_ms"]),
            f(&c["latency"]["p99_ms"]),
            f(&c["local"]["p99_ms"]),
            f(&c["remote"]["p50_ms"]),
            f(&c["writes"]["p50_ms"]),
            format!("{}/{}", u(&c["lost_increments"]), u(&c["increments_acked"])),
            u(&c["ryw_violations"]),
            u(&c["shed"]),
            f(&c["replication_lag_normal"]["p99_ms"]),
            if c["converged"].as_bool() == Some(true) { "yes" } else { "NO" }
        );
    }
    let c0 = &d["configs"][0];
    println!("\n(outage % = answered while us-east was down, every client; us out % = us clients only; loc p99 = served by the");
    println!(" nearest region on the first try; rem p50 = anything that crossed regions; lost incr = acknowledged likes missing");
    println!(" from the final counters; RYW = reads that missed the reader's own acknowledged write; lag p99 = replication lag");
    println!(" before the outage, ms; conv = every region identical at the end.)");
    println!(
        "Outage, every configuration: health checks marked us-east down after {:.0} ms, the last client paid a connect timeout at {:.0} ms",
        f(&c0["detect_ms"]), f(&c0["routing_rto_ms"])
    );
    println!(
        "(routing RTO, bounded by detection plus the 5 s DNS TTL); after recovery the backlog drained in {:.0} ms and us-east rejoined rotation after {:.0} ms;",
        f(&c0["catch_up_ms"]), f(&c0["failback_ms"])
    );
    println!(
        "{} acknowledged write(s) had not left us-east when it crashed, 0 were stranded (the crash came with the links up), cross-region traffic {:.1} MB.",
        c0["unreplicated_at_crash"],
        f(&c0["cross_region_bytes"]) / 1e6
    );
    let cap = &d["capacity"];
    println!(
        "\nCapacity at {:.0} req/s peak ({:.0}% writes), {:.0} req/s per node at {:.0}% target utilisation:",
        f(&cap["peak_rps"]),
        f(&cap["write_fraction"]) * 100.0,
        f(&cap["node_rps"]),
        f(&cap["target_utilisation"]) * 100.0
    );
    for r in cap["regions"].as_array().expect("regions") {
        println!(
            "  {:<9} own peak {:>6.0} req/s, worst case {:>6.0} req/s (absorbs {:<6}) -> {:>3} nodes sized N, {:>3} sized N+1 ({}% busy normally)",
            r["region"].as_str().unwrap_or("?"),
            f(&r["own_peak_rps"]),
            f(&r["worst_case_rps"]),
            r["absorbs"].as_str().unwrap_or("nobody"),
            r["nodes_sized_n"],
            r["nodes_sized_n_plus_1"],
            r["normal_utilisation_pct"]
        );
    }
    println!(
        "  total {} nodes sized N, {} sized N+1 (+{}%); replication {:.0} MB/s = {:.0} GB/month = ${:.0}/month at ${}/GB; {:.0} GB per region",
        cap["total_nodes_n"],
        cap["total_nodes_n_plus_1"],
        cap["extra_for_n_plus_1_pct"],
        f(&cap["replication_bytes_per_s"]) / 1e6,
        f(&cap["replication_gb_per_month"]),
        f(&cap["replication_dollars_per_month"]),
        cap["dollars_per_gb"],
        f(&cap["storage_gb_per_region"])
    );
    if sim_only {
        return;
    }
    let (clients, per_client) = (8, 500);
    println!(
        "\nReal HTTP run (machine-dependent timings): {clients} clients x {per_client} requests on 127.0.0.1:0, each user's requests"
    );
    println!("bouncing between india, europe and us with a session token; then us-east crashes, us writes fail over, us-east recovers.");
    match http_run(clients, per_client) {
        Ok(r) => {
            println!(
                "{} requests in {} ms = {} req/s; wall latency p50 {} us, p95 {} us, p99 {} us; simulated local p50 {:.2} ms, p99 {:.2} ms",
                r.requests,
                r.elapsed_ms,
                r.req_per_s,
                r.p50_us,
                r.p95_us,
                r.p99_us,
                r.sim_local_p50_p99_us.0 as f64 / 1000.0,
                r.sim_local_p50_p99_us.1 as f64 / 1000.0
            );
            println!(
                "reads {} writes {} (likes {}), 200: {}, errors {}, read-your-writes violations {}, reads that waited for the token {}; /metrics counted {} ({} ok);",
                r.reads,
                r.writes,
                r.likes,
                r.ok,
                r.errors,
                r.ryw_violations,
                r.session_waits,
                r.metrics_requests,
                r.metrics_ok
            );
            println!(
                "outage: us writes accepted {}/10 (by eu-west {}/10), read back on us-east after recovery {}/10, like counter exact in {}/3 regions, divergent keys {} -> {}",
                r.outage_accepted,
                r.outage_served_by_eu_west,
                r.failback_read_back,
                r.counter_exact,
                r.divergent_after_recovery,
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
