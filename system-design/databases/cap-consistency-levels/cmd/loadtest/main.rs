//! `make load-test`: the deterministic two-region simulation (every
//! consistency level through a 10 s partition), the retry-storm and
//! partitioning numbers, then a short real HTTP run.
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

use cap_consistency_levels::loadtest::http_run;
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
        "Simulation (virtual clock, deterministic): 5 replicas (3 us-east, 2 eu-west), {} + {} clients, {} s,",
        w["clients_per_region"][0],
        w["clients_per_region"][1],
        u(&w["duration_ms"]) / 1000
    );
    println!(
        "partition between the regions from {} s to {} s; {} register keys and {} counters (Zipf s = {}),",
        u(&w["partition_ms"][0]) / 1000,
        u(&w["partition_ms"][1]) / 1000,
        w["register_keys"],
        w["counter_keys"],
        w["zipf_s"]
    );
    println!(
        "{}% reads, {}% writes, {}% read-modify-write increments; {}% of requests go to the other region.\n",
        f(&w["mix"]["read"]) * 100.0,
        f(&w["mix"]["write"]) * 100.0,
        f(&w["mix"]["increment"]) * 100.0,
        f(&w["roam_share"]) * 100.0
    );
    println!(
        "{:<22} {:>7} {:>9} {:>9} {:>8} {:>8} {:>8} {:>8} {:>6} {:>6} {:>5} {:>4} {:>6} {:>9} {:>8}",
        "level",
        "avail %",
        "part us %",
        "part eu %",
        "p50 ms",
        "p95 ms",
        "p99 ms",
        "eu p50",
        "lin ✗",
        "stale",
        "RYW ✗",
        "MR ✗",
        "lost",
        "div@heal",
        "conv ms"
    );
    for c in d["configs"].as_array().expect("configs") {
        println!(
            "{:<22} {:>7.2} {:>9.2} {:>9.2} {:>8.2} {:>8.2} {:>8.2} {:>8.2} {:>6} {:>6} {:>5} {:>4} {:>6} {:>9} {:>8}",
            c["name"].as_str().unwrap_or("?"),
            f(&c["availability_pct"]),
            f(&c["partition_availability_pct"]["us_east"]),
            f(&c["partition_availability_pct"]["eu_west"]),
            f(&c["latency"]["p50_ms"]),
            f(&c["latency"]["p95_ms"]),
            f(&c["latency"]["p99_ms"]),
            f(&c["normal_latency"]["eu_west"]["p50_ms"]),
            u(&c["linearizability"]["violations"]),
            u(&c["stale_reads"]),
            u(&c["read_your_writes_violations"]),
            u(&c["monotonic_read_violations"]),
            format!("{}/{}", u(&c["lost_updates"]), u(&c["increments_acked"])),
            u(&c["divergent_keys_at_heal"]),
            c["converge_ms"].as_u64().map_or("never".to_string(), |v| v.to_string())
        );
    }
    println!("\n(part = availability while partitioned, by the client's region; p50/p95/p99 over every answered request;");
    println!(" eu p50 = eu-west clients outside the partition; lin ✗ = linearizability violations; lost = acknowledged");
    println!(" increments missing from the final counters (LWW read-modify-write); div@heal = keys whose replicas differ");
    println!(
        " when the partition heals; conv ms = time after healing until every replica agrees.)"
    );
    let rs = &d["retry_storm_quorum_eu_west_during_partition"];
    println!(
        "\nRetry storm (QUORUM, eu-west during the partition): with backoff {} requests ({} refused), without {} ({} refused).",
        rs["with_backoff"]["requests"], rs["with_backoff"]["refused"], rs["without_backoff"]["requests"], rs["without_backoff"]["refused"]
    );
    let p = &d["partitioning"];
    println!(
        "Partitioning: {} keys on {} nodes (6 + 6, RF 3 + 2); share of copies per us-east node {}% to {}% (ideal {}%), \
         per eu-west node {}% to {}% (ideal {}%);\nadding a 13th node in us-east moves {}% of keys (ideal 3/7 = {}%, {} copies streamed) \
         vs {}% with hash mod N; the hottest key (Zipf 1.1) is {}% of traffic.",
        p["keys"],
        p["nodes"],
        p["copies_per_node_pct"]["us_east"]["min"],
        p["copies_per_node_pct"]["us_east"]["max"],
        p["copies_per_node_pct"]["us_east"]["ideal"],
        p["copies_per_node_pct"]["eu_west"]["min"],
        p["copies_per_node_pct"]["eu_west"]["max"],
        p["copies_per_node_pct"]["eu_west"]["ideal"],
        p["add_13th_node_us_east"]["keys_moved_pct"],
        p["add_13th_node_us_east"]["ideal_moved_pct"],
        p["add_13th_node_us_east"]["copies_streamed"],
        p["hash_mod_6_to_7_us_east_moved_pct"],
        p["zipf_1_1"]["hottest_key_share_pct"]
    );
    if sim_only {
        return;
    }
    let (clients, per_client) = (8, 500);
    println!(
        "\nReal HTTP run (machine-dependent timings): {clients} clients x {per_client} requests on 127.0.0.1:0 \
         (own keys written at every level and read back at ONE with a session token, 20% shared keys at QUORUM),"
    );
    println!("then a partition: eu-west QUORUM writes must be refused, ONE writes accepted and readable at ALL after healing.");
    match http_run(clients, per_client) {
        Ok(r) => {
            println!(
                "{} requests in {} ms = {} req/s; wall latency p50 {} us, p95 {} us, p99 {} us; simulated QUORUM p50 {:.2} ms, p99 {:.2} ms",
                r.requests,
                r.elapsed_ms,
                r.req_per_s,
                r.p50_us,
                r.p95_us,
                r.p99_us,
                r.sim_quorum_p50_p99_us.0 as f64 / 1000.0,
                r.sim_quorum_p50_p99_us.1 as f64 / 1000.0
            );
            println!(
                "reads {} writes {} (200: {}, 404: {}), errors {}, read-your-writes violations {}; /metrics counted {} requests ({} ok);",
                r.reads, r.writes, r.ok, r.not_found, r.errors, r.ryw_violations, r.metrics_requests, r.metrics_ok
            );
            println!(
                "partition: QUORUM refused {}/10, ONE accepted {}/10, read back at ALL after healing {}/10, divergent keys after 10 s {} -> {}",
                r.partition_refused,
                r.partition_accepted,
                r.partition_read_back,
                r.divergent_after_heal,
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
