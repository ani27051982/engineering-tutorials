//! Compare every scenario with its checked-in golden file, and pin the
//! claims the README and the diagrams make from them.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::Value;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::OnceLock;

/// Every scenario, run once for all the tests here.
fn all() -> &'static [(&'static str, Value)] {
    static ALL: OnceLock<Vec<(&'static str, Value)>> = OnceLock::new();
    ALL.get_or_init(scenarios::all)
}

fn by_name() -> HashMap<&'static str, &'static Value> {
    all().iter().map(|(n, v)| (*n, v)).collect()
}

fn golden_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("tests")
        .join("regression")
        .join("golden")
}

fn f(v: &Value) -> f64 {
    v.as_f64().unwrap_or_else(|| panic!("not a number: {v}"))
}

fn named<'a>(list: &'a Value, key: &str, name: &str) -> &'a Value {
    list.as_array()
        .unwrap()
        .iter()
        .find(|c| c[key] == name)
        .unwrap_or_else(|| panic!("no entry {name}"))
}

#[test]
fn every_scenario_matches_its_golden_file() {
    assert_eq!(all().len(), 7);
    for (name, actual) in all() {
        let path = golden_dir().join(format!("{name}.json"));
        let text = std::fs::read_to_string(&path)
            .unwrap_or_else(|e| panic!("{}: {e} (run `make golden`)", path.display()));
        let expected: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(
            actual, &expected,
            "{name}.json differs from the scenario; run `make golden` only if the change is intended"
        );
    }
}

#[test]
fn no_stray_golden_files() {
    let names: Vec<String> = all().iter().map(|(n, _)| format!("{n}.json")).collect();
    for entry in std::fs::read_dir(golden_dir()).unwrap() {
        let file = entry.unwrap().file_name().into_string().unwrap();
        assert!(
            names.contains(&file),
            "{file} is not produced by any scenario"
        );
    }
}

/// Example 1: latency routing keeps everyone local; a crash costs its
/// clients a connect timeout until health checks and DNS catch up.
#[test]
fn routing_claims() {
    let g = by_name()["routing"];
    let lat = named(&g["policies"], "policy", "latency");
    for w in lat["writes"].as_array().unwrap() {
        assert!(f(&w["latency_ms"]) < 20.0, "{w}");
    }
    let fo = named(&g["policies"], "policy", "failover (primary us-east)");
    assert_eq!(fo["writes"][0]["region"], "us-east");
    assert!(f(&fo["writes"][0]["latency_ms"]) > 190.0);
    let c = &g["us_east_crash_seen_from_us"];
    assert_eq!(f(&c["health_check_marked_down_ms"]), 3000.0);
    let rto = f(&c["routing_rto_ms"]);
    assert!(rto > 3000.0 && rto <= 3000.0 + 5000.0, "{rto}");
    let tl = c["timeline"].as_array().unwrap();
    assert_eq!(tl[0]["attempts"], 2);
    assert_eq!(tl[0]["region"], "eu-west");
    assert!(f(&tl[0]["latency_ms"][0]) > 300.0);
    assert_eq!(tl.last().unwrap()["region"], "us-east");
    assert!(tl.iter().all(|r| r["outcome"] == "ok"));
    let d = &g["drain_eu_west"];
    assert_eq!(d["failed_requests"], 0);
    assert!(f(&d["evacuation_ms"]) <= 5000.0);
    assert_eq!(d["eu_west_backlog_1s_later"], 0);
}

/// Example 2: what each conflict strategy does with concurrent writes.
#[test]
fn conflict_claims() {
    let g = by_name()["conflicts"];
    let skew = g["clock_skew"].as_array().unwrap();
    assert_eq!(skew[0]["clock"], "physical");
    assert_eq!(skew[0]["later_write_lost"], true);
    assert_eq!(skew[1]["clock"], "hybrid");
    assert_eq!(skew[1]["later_write_lost"], false);
    let reg = &g["concurrent_register_lww"];
    assert_eq!(reg["both_acknowledged"], true);
    assert_eq!(reg["silently_lost"].as_array().unwrap().len(), 1);
    let c = |s| named(&g["counters"], "strategy", s);
    assert!(c("lww")["lost"].as_u64().unwrap() > 0);
    assert_eq!(c("crdt")["lost"], 0);
    assert_eq!(c("home")["lost"], 0);
    assert_eq!(c("crdt")["final_value"], 150);
    // Home: only the home's own clients write locally.
    let home_lat: Vec<f64> = c("home")["write_latency"]
        .as_array()
        .unwrap()
        .iter()
        .map(|x| f(&x["p50_ms"]))
        .collect();
    assert_eq!(home_lat.iter().filter(|&&x| x < 20.0).count(), 1);
    assert!(home_lat.iter().any(|&x| x > 100.0));
    let s = |st| named(&g["sets"], "strategy", st);
    assert!(!s("lww")["acknowledged_adds_missing"]
        .as_array()
        .unwrap()
        .is_empty());
    assert_eq!(s("crdt")["final"], "crdt,geo,rust");
    let sb = |st| named(&g["split_brain"], "strategy", st);
    assert!(sb("lww")["lost_increments"].as_u64().unwrap() > 0);
    assert_eq!(sb("crdt")["lost_increments"], 0);
    assert_eq!(f(&sb("crdt")["us_side"]["availability_pct"]), 100.0);
    assert!(f(&sb("home")["us_side"]["availability_pct"]) < 10.0);
    assert_eq!(sb("home")["lost_increments"], 0);
    for st in ["lww", "crdt", "home"] {
        assert_eq!(sb(st)["converged"], true, "{st}");
        assert_eq!(c(st)["converged"], true, "{st}");
    }
    assert_eq!(g["comparison"].as_array().unwrap().len(), 3);
}

/// Example 3: only a single home or a majority keeps names unique.
#[test]
fn uniqueness_claims() {
    let g = by_name()["uniqueness"];
    let m = |s| named(&g["modes"], "mode", s);
    assert_eq!(m("local")["users_told_yes"].as_array().unwrap().len(), 2);
    assert_eq!(m("local")["users_told_yes_who_lost_the_name"], 1);
    for s in ["single-home", "majority"] {
        assert_eq!(m(s)["users_told_yes"].as_array().unwrap().len(), 1, "{s}");
        assert_eq!(m(s)["users_told_yes_who_lost_the_name"], 0, "{s}");
        assert_eq!(m(s)["converged"], true);
    }
    assert_eq!(m("majority")["us_east_down_claims_from_india_ok"], "30/30");
    assert_eq!(m("majority")["us_east_cut_off_claims_from_us_ok"], "0/30");
    assert_ne!(
        m("single-home")["us_east_down_claims_from_india_ok"],
        "30/30"
    );
    for l in m("majority")["claim_latency"].as_array().unwrap() {
        assert!(f(&l["p50_ms"]) > 80.0, "{l}");
    }
}

/// Example 4: the session token gives read-your-writes across regions and
/// fails closed when it cannot.
#[test]
fn session_claims() {
    let g = by_name()["sessions"];
    let b = &g["bounce"];
    assert_eq!(b["read_from_us_without_token"]["outcome"], "not_found");
    assert_eq!(b["read_from_us_with_token"]["value"], "v1");
    let w = f(&b["read_from_us_with_token"]["session_wait_ms"]);
    assert!(w > 0.0 && w < 250.0, "{w}");
    let m = &g["monotonic_reads"];
    assert_eq!(m["went_back_in_time_without_token"], true);
    assert_eq!(m["then_india_with_token"]["value"], "v2");
    let cut = &g["eu_west_us_east_link_cut"];
    assert_eq!(cut["executed_at"], "ap-south");
    assert_eq!(cut["value"], "v1");
    assert_eq!(g["writer_region_cut_off_with_token"]["outcome"], "timeout");
    assert_eq!(g["writer_region_cut_off_without_token"]["value"], "v1");
    assert_eq!(g["after_heal"]["value"], "v2");
}

/// Example 5: evacuation loses nothing; a crash loses what had not left
/// the region; home failover fences; a naive move loses a write.
#[test]
fn failover_claims() {
    let g = by_name()["failover"];
    let p = &g["planned_evacuation"];
    assert_eq!(p["failed_writes"], 0);
    assert_eq!(p["stranded"], 0);
    assert_eq!(f(&p["rpo_ms"]), 0.0);
    let u = &g["unplanned_crash"];
    assert_eq!(u["stranded_after_in_flight_landed"], 100);
    let rpo = f(&u["rpo_if_region_lost_ms"]);
    assert!(rpo > 900.0 && rpo <= 1000.0, "{rpo}");
    assert_eq!(f(&u["availability_during_outage_pct"]), 100.0);
    assert_eq!(u["converged"], true);
    let h = &g["home_failover"];
    assert_eq!(h["acknowledged_writes_fenced"], 1);
    assert_eq!(h["failover_to"], "eu-west");
    assert_ne!(h["cart_after_recovery"]["us-east"], "2 items");
    assert_eq!(h["converged"], true);
    let mv = g["user_move"].as_array().unwrap();
    assert_eq!(mv[0]["newest_write_survived"], false);
    assert_eq!(mv[1]["newest_write_survived"], true);
    assert!(f(&mv[1]["move_took_ms"]) > 0.0);
    let r = &g["partitioning"]["rebalance"];
    assert_eq!(r["users_moved"], r["moves_completed"]);
}

/// Example 6: lag, catch-up, anti-entropy.
#[test]
fn replication_claims() {
    let g = by_name()["replication"];
    let s = &g["steady"];
    assert!(f(&s["lag_p99_ms"]) < 150.0);
    assert_eq!(s["retransmits"], 0);
    assert_eq!(s["out_of_order_dropped"], 0);
    let nf = &g["non_fifo_links"];
    assert!(f(&nf["lag_p99_ms"]) > 5.0 * f(&s["lag_p99_ms"]));
    let lossy = &g["lossy_links_5pct"];
    let tuned = &g["lossy_links_5pct_rto_250ms"];
    assert!(f(&tuned["lag_p99_ms"]) < f(&lossy["lag_p99_ms"]));
    for k in [
        "steady",
        "lossy_links_5pct",
        "non_fifo_links",
        "partition_10s",
        "partition_10s_log_cap_500",
    ] {
        assert_eq!(g[k]["converged"], true, "{k}");
    }
    assert_eq!(g["partition_10s"]["log_truncated"], false);
    assert_eq!(g["partition_10s"]["anti_entropy_runs"], 0);
    let t = &g["partition_10s_log_cap_500"];
    assert_eq!(t["log_truncated"], true);
    assert!(t["anti_entropy_runs"].as_u64().unwrap() > 0);
    let m = &g["merkle"];
    assert_eq!(m["keys_differing"], 7);
    assert!(m["keys_sent"].as_u64().unwrap() < 400);
    assert_eq!(m["round_trips"], 11);
}

/// The load test table in the README.
#[test]
fn loadtest_claims() {
    let g = by_name()["loadtest"];
    let c = |n| named(&g["configs"], "name", n);
    let lww = c("LWW, N+1 capacity");
    let crdt = c("CRDT, N+1 capacity");
    let home = c("Home region, N+1 capacity");
    let thin = c("CRDT, N capacity (no headroom)");
    assert!(lww["lost_increments"].as_u64().unwrap() > 0);
    assert!(lww["lww_discards"].as_u64().unwrap() > 0);
    for x in [crdt, home, thin] {
        assert_eq!(x["lost_increments"], 0);
    }
    for x in [lww, crdt, home, thin] {
        assert_eq!(x["converged"], true);
        assert_eq!(x["ryw_violations"], 0);
        assert!(f(&x["replication_lag_normal"]["p99_ms"]) < 150.0);
    }
    for x in [lww, crdt] {
        assert_eq!(f(&x["availability"]["pct"]), 100.0);
        assert!(f(&x["local"]["p99_ms"]) < 25.0);
        assert_eq!(x["shed"], 0);
    }
    assert!(f(&home["during_outage"]["pct"]) < 100.0);
    assert!(f(&home["writes"]["p50_ms"]) > f(&crdt["writes"]["p50_ms"]));
    assert!(thin["shed"].as_u64().unwrap() > 0);
    assert!(
        f(&thin["during_outage_us_clients"]["pct"]) < f(&crdt["during_outage_us_clients"]["pct"])
    );
    let cap = &g["capacity"];
    assert_eq!(cap["total_nodes_n"], 200);
    assert_eq!(cap["total_nodes_n_plus_1"], 350);
    assert_eq!(f(&cap["replication_dollars_per_month"]), 2073.6);
}
