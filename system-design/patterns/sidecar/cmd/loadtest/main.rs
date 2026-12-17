//! `make load-test`: the deterministic mesh simulation, then a short real
//! HTTP run through the demo mesh.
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

use sidecar::cost::{compare_topologies, simulate_overhead, Mode};
use sidecar::loadtest::http_run;
use sidecar::sim::{run_rollout, run_storm, run_traffic, standard_fleet};

fn main() {
    let sim_only = std::env::args().any(|a| a == "--sim");

    let (mesh, p, rollout) = run_rollout();
    println!(
        "1. Config rollout (virtual clock, deterministic): {} sidecars, {} services x {} endpoints, each calls {};",
        mesh.pods,
        mesh.services,
        mesh.endpoints_per_service(),
        mesh.deps_per_service
    );
    println!(
        "   a rolling deploy replaces svc-000's {} endpoints, one every {} ms; control plane: {} cores, 1 Gbit/s, {} ms debounce.\n",
        p.changes, p.change_every_ms, p.cores, p.debounce_ms
    );
    println!(
        "{:<26} {:>9} {:>8} {:>6} {:>7} {:>10} {:>9} {:>9} {:>9} {:>9} {:>9}",
        "push",
        "config KB",
        "affected",
        "full",
        "delta",
        "deploy MB",
        "conv p50",
        "conv p99",
        "conv max",
        "cold p99",
        "cold MB"
    );
    for r in &rollout {
        println!(
            "{:<26} {:>9.1} {:>8} {:>6} {:>7} {:>10.2} {:>9.1} {:>9.1} {:>9.1} {:>9.1} {:>9.2}",
            r.name,
            r.config_kb,
            r.affected,
            r.full_pushes,
            r.delta_pushes,
            r.deploy_mb,
            r.converge_p50_ms,
            r.converge_p99_ms,
            r.converge_max_ms,
            r.cold_p99_ms,
            r.cold_mb
        );
    }
    println!("(conv = ms from an endpoint change to an affected sidecar running it; cold = first config after a control-plane restart, ms)\n");

    let (w, traffic) = run_traffic();
    println!(
        "2. Traffic: {} client sidecars x {} req/s for {} s to {} endpoints; endpoint {:?} stops answering at {} s (per try 200 ms, deadline 1 s).\n",
        w.pods, w.rate_per_pod, w.duration_ms / 1000, w.endpoints, w.bad, w.bad_from_ms / 1000
    );
    print_traffic(&traffic);
    let (_, storm) = run_storm();
    println!("\n3. Retry storm: 3 of 10 endpoints answer 503 from 5 s; an endpoint over 1,500 tries/s (50% headroom) times out everything.\n");
    print_traffic(&storm);

    println!("\n4. Latency added by the proxies (10,000 calls, deterministic model):\n");
    println!(
        "{:<30} {:>5} {:>9} {:>9} {:>9}",
        "data plane", "hops", "p50 ms", "p95 ms", "p99 ms"
    );
    for mode in [Mode::Sidecar, Mode::NodeL4, Mode::NodeWithWaypoint] {
        for hops in [1, 3] {
            let o = simulate_overhead(mode, hops, 10_000, 7);
            println!(
                "{:<30} {:>5} {:>9.3} {:>9.3} {:>9.3}",
                o.mode, o.hops, o.p50_ms, o.p95_ms, o.p99_ms
            );
        }
    }
    let f = standard_fleet();
    println!(
        "\n5. Memory and push fan-out ({} pods on {} nodes; whole config {} KB, scoped {} KB, one change {} B):\n",
        f.pods, f.nodes, f.full_config_bytes / 1000, f.scoped_config_bytes / 1000, f.delta_bytes
    );
    println!(
        "{:<40} {:>7} {:>8} {:>8} {:>8} {:>9} {:>8} {:>6}",
        "topology", "proxies", "MB each", "MB/pod", "fleet GB", "receivers", "push KB", "blast"
    );
    for r in compare_topologies(&f) {
        println!(
            "{:<40} {:>7} {:>8.1} {:>8.1} {:>8.2} {:>9} {:>8.1} {:>6}",
            r.name,
            r.proxies,
            r.mb_per_proxy,
            r.mb_per_pod,
            r.fleet_gb,
            r.push_receivers,
            r.push_kb,
            r.blast_radius_pods
        );
    }
    if sim_only {
        return;
    }
    let (clients, per_client) = (8, 250);
    println!("\nReal HTTP run (machine-dependent timings): {clients} clients x {per_client} requests per path on 127.0.0.1:0");
    match http_run(clients, per_client) {
        Ok(r) => {
            println!(
                "{:<12} {:>8} {:>6} {:>7} {:>8} {:>8} {:>8} {:>8}",
                "path", "requests", "200", "errors", "req/s", "p50 us", "p95 us", "p99 us"
            );
            for p in &r.paths {
                println!(
                    "{:<12} {:>8} {:>6} {:>7} {:>8} {:>8} {:>8} {:>8}",
                    p.path, p.requests, p.ok, p.errors, p.req_per_s, p.p50_us, p.p95_us, p.p99_us
                );
            }
            println!(
                "added by one mesh hop (2 sidecars) at p50: {} us; per replica {:?}; /metrics outbound 200 {}, orders inbound 200 {}, inventory inbound 200 {} -> {}",
                r.p50("mesh hop").saturating_sub(r.p50("direct")),
                r.per_replica,
                r.outbound_ok,
                r.orders_inbound_ok,
                r.inventory_inbound_ok,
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

fn print_traffic(rows: &[sidecar::sim::TrafficReport]) {
    println!(
        "{:<40} {:>9} {:>7} {:>7} {:>7} {:>9} {:>8} {:>8} {:>7} {:>8}",
        "configuration",
        "success %",
        "p50 ms",
        "p95 ms",
        "p99 ms",
        "tries/req",
        "refused",
        "ejected",
        "bad %",
        "detect"
    );
    for r in rows {
        println!(
            "{:<40} {:>9.3} {:>7.1} {:>7.1} {:>7.1} {:>9.3} {:>8} {:>8} {:>7.3} {:>8.0}",
            r.name,
            r.success_pct,
            r.p50_ms,
            r.p95_ms,
            r.p99_ms,
            r.tries_per_request,
            r.budget_refused,
            r.sidecars_ejected,
            r.bad_tries_pct,
            r.detect_p99_ms
        );
    }
}
