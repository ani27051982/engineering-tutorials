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
        assert_eq!(actual, &expected, "{name}.json differs from the scenario; run `make golden` only if the change is intended");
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

/// Example 1: R + W > N is exactly full overlap; with rf = [3, 2] the
/// level pairs that overlap are the ones the README lists.
#[test]
fn quorum_math_claims() {
    let g = by_name()["quorum_math"];
    for row in g["r_w_table"].as_array().unwrap() {
        assert_eq!(
            row["r_plus_w_gt_n"].as_bool().unwrap(),
            f(&row["overlap_pct"]) == 100.0,
            "{row}"
        );
    }
    let rw = |r: u64, w: u64| {
        g["r_w_table"]
            .as_array()
            .unwrap()
            .iter()
            .find(|x| x["r"] == r && x["w"] == w)
            .unwrap()
            .clone()
    };
    assert_eq!(f(&rw(2, 2)["overlap_pct"]), 70.0);
    assert_eq!(f(&rw(3, 3)["overlap_pct"]), 100.0);
    let lq = g["pairs"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["write"] == "local_quorum in us-east" && p["read"] == "local_quorum in eu-west")
        .unwrap();
    assert_eq!(lq["guaranteed"], false);
    assert_eq!(lq["written_on"], serde_json::json!(["a0", "a1"]));
    let runs = g["runs"].as_array().unwrap();
    assert_eq!(
        runs[0]["stale"], true,
        "LOCAL_QUORUM across regions 10 ms later"
    );
    assert_eq!(runs[1]["stale"], false);
    assert_eq!(runs[2]["stale"], false, "QUORUM + QUORUM");
    assert!(f(&runs[2]["read_ms"]) > 60.0, "and it pays the ocean");
    assert_eq!(runs[3]["stale"], true);
}

/// Example 2: the checker's verdicts, and a QUORUM read without repair
/// going back in time while blocking repair prevents it.
#[test]
fn linearizability_claims() {
    let g = by_name()["linearizability"];
    let verdicts: Vec<bool> = g["histories"]
        .as_array()
        .unwrap()
        .iter()
        .map(|h| h["linearizable"].as_bool().unwrap())
        .collect();
    assert_eq!(verdicts, vec![true, false, false, true]);
    let off = named(&g["cluster_runs"], "name", "QUORUM, no read repair");
    let on = named(&g["cluster_runs"], "name", "QUORUM, blocking read repair");
    assert_eq!(
        (off["linearizable"].as_bool(), on["linearizable"].as_bool()),
        (Some(false), Some(true))
    );
    assert_eq!(off["ops"][2]["value"], "v2");
    assert_eq!(
        off["ops"][3]["value"], "v1",
        "the later read goes back in time"
    );
    assert_eq!(on["ops"][3]["value"], "v2");
    assert_eq!(on["replicas_repaired_by_first_read"], 2);
    assert_eq!(
        on["if_timeouts_were_failures"]["linearizable"], false,
        "a timeout is not a failure"
    );
}

/// Example 3: each anomaly without a token, none with one, and the price.
#[test]
fn session_claims() {
    let g = by_name()["sessions"];
    for case in g["cases"].as_array().unwrap() {
        let name = case["case"].as_str().unwrap();
        let plain = &case["plain"]["violations"];
        let tok = &case["with_token"]["violations"];
        assert!(plain[name].as_u64().unwrap() >= 1, "{name}");
        assert_eq!(
            tok["read_your_writes"].as_u64().unwrap()
                + tok["monotonic_reads"].as_u64().unwrap()
                + tok["causal"].as_u64().unwrap(),
            0
        );
        assert!(
            f(&case["with_token"]["last_read_ms"]) >= f(&case["plain"]["last_read_ms"]),
            "the token costs time"
        );
    }
    let p = g["during_partition_client_moved_to_eu_west"]
        .as_array()
        .unwrap();
    assert_eq!(
        (p[0]["outcome"].as_str(), p[1]["outcome"].as_str()),
        (Some("ok"), Some("unavailable"))
    );
    assert!(
        p[0]["value"].is_null(),
        "without a token: a stale (empty) answer"
    );
}

/// Example 4: CP refuses, AP diverges; LWW loses increments, vector clocks
/// keep siblings, CRDTs merge.
#[test]
fn cap_claims() {
    let g = by_name()["cap"];
    let runs = &g["partition_runs"];
    let cp = named(runs, "name", "CP: QUORUM, last writer wins");
    assert!(f(&cp["availability_pct"]) < 70.0);
    assert_eq!(cp["accepted"]["eu_west"], 0);
    assert_eq!(cp["lost_increments"], 0);
    let lww = named(runs, "name", "AP: LOCAL_QUORUM, last writer wins");
    assert_eq!(f(&lww["availability_pct"]), 100.0);
    assert_eq!(lww["increments_acknowledged"], 50);
    assert_eq!(
        (lww["likes"].as_u64(), lww["lost_increments"].as_u64()),
        (Some(130), Some(20))
    );
    let vc = named(runs, "name", "AP: LOCAL_QUORUM, vector clocks");
    assert_eq!(vc["likes_siblings"].as_array().unwrap().len(), 2);
    assert_eq!(vc["resolve_likes_by_sum"]["double_counted"], 100);
    assert_eq!(
        vc["resolve_cart_by_union"]["removed_items_back"],
        serde_json::json!(["eggs", "milk"])
    );
    let crdt = named(runs, "name", "AP: LOCAL_QUORUM, CRDTs");
    assert_eq!(
        (crdt["likes"].as_u64(), crdt["lost_increments"].as_u64()),
        (Some(150), Some(0))
    );
    assert_eq!(crdt["cart"], "[apple,cheese]");
    assert_eq!(g["lww_clock_skew"]["later_write_lost"], true);
    let pacelc = g["pacelc_else_latency"].as_array().unwrap();
    let q = pacelc.iter().find(|x| x["cl"] == "quorum").unwrap();
    assert!(f(&q["us_east"]["p50_ms"]) < 5.0 && f(&q["eu_west"]["p50_ms"]) > 60.0);
}

/// Example 5: sloppy quorum stays writable but a home-side read misses the
/// acknowledged write until handoff.
#[test]
fn sloppy_quorum_claims() {
    let g = by_name()["sloppy_quorum"];
    let strict = &g["runs"][0];
    let sloppy = &g["runs"][1];
    assert_eq!(strict["write_during_partition"]["outcome"], "unavailable");
    assert_eq!(sloppy["write_during_partition"]["outcome"], "ok");
    assert_eq!(
        sloppy["read_on_home_side"]["value"], "v1",
        "R + W > N did not save this read"
    );
    assert_eq!(sloppy["read_after_heal"], "v2");
    assert!(sloppy["handed_off_ms_after_heal"].as_u64().is_some());
}

/// Example 6: Merkle trees narrow the search; read repair alone leaves
/// unread keys divergent; the hint window bounds hints.
#[test]
fn anti_entropy_claims() {
    let g = by_name()["anti_entropy"];
    // A differing leaf holds at least the key that differs, however deep the
    // tree is, so fewer keys than that can never be exchanged.
    for d in g["merkle"]["by_depth"].as_array().unwrap() {
        assert!(d["keys_in_differing_leaves"].as_u64().unwrap() >= 25, "{d}");
    }
    let runs = &g["replica_missed_500_writes"];
    let rr = named(runs, "name", "read repair only");
    let ae = named(runs, "name", "read repair + anti-entropy every 2 s");
    assert!(rr["divergent_after_20_s"].as_u64().unwrap() > 400);
    assert_eq!(ae["divergent_after_20_s"], 0);
    // Nothing is repaired before the reads begin, 1.5 s after the restart.
    assert!(ae["converged_ms_after_restart"].as_u64().unwrap() > 1_500);
    let hw = g["hint_window_5s"].as_array().unwrap();
    assert_eq!(
        (
            hw[0]["hints_skipped_window"].as_u64(),
            hw[0]["still_divergent"].as_u64()
        ),
        (Some(0), Some(0))
    );
    assert!(hw[1]["hints_skipped_window"].as_u64().unwrap() > 0);
    assert_eq!(hw[1]["hints_stored"], hw[1]["hints_delivered"]);
    assert_eq!(hw[1]["still_divergent"], hw[1]["hints_skipped_window"]);
}

/// The load test's headline: QUORUM and ALL linearizable with no stale
/// reads, ONE and LOCAL_QUORUM always available and not, tokens remove the
/// session anomalies, and every level converges after healing.
#[test]
fn loadtest_claims() {
    let g = by_name()["loadtest"];
    let c = |n: &str| named(&g["configs"], "name", n).clone();
    for n in ["QUORUM", "ALL"] {
        assert_eq!(c(n)["linearizability"]["violations"], 0, "{n}");
        assert_eq!(c(n)["linearizability"]["unknown"], 0, "{n}");
        assert_eq!(c(n)["stale_reads"], 0, "{n}");
    }
    for n in ["ONE", "LOCAL_QUORUM"] {
        assert_eq!(f(&c(n)["availability_pct"]), 100.0, "{n}");
        assert!(
            c(n)["linearizability"]["violations"].as_u64().unwrap() > 100,
            "{n}"
        );
        assert!(
            c(n)["read_your_writes_violations"].as_u64().unwrap() > 0,
            "{n}"
        );
    }
    let t = c("ONE + session tokens");
    assert_eq!(
        (
            t["read_your_writes_violations"].as_u64(),
            t["monotonic_read_violations"].as_u64(),
            t["causal_violations"].as_u64()
        ),
        (Some(0), Some(0), Some(0))
    );
    assert!(f(&t["availability_pct"]) < 100.0);
    let q = c("QUORUM");
    assert!(f(&q["partition_availability_pct"]["us_east"]) > 85.0);
    assert!(f(&q["partition_availability_pct"]["eu_west"]) < 15.0);
    assert!(f(&q["normal_latency"]["eu_west"]["p50_ms"]) > 60.0);
    assert!(f(&q["normal_latency"]["us_east"]["p50_ms"]) < 5.0);
    assert_eq!(f(&c("ALL")["partition_availability_pct"]["us_east"]), 0.0);
    for cfg in g["configs"].as_array().unwrap() {
        assert!(cfg["converge_ms"].as_u64().is_some(), "{}", cfg["name"]);
        assert_eq!(cfg["divergent_at_end"], 0);
    }
    // Lost increments: read-modify-write under LWW loses updates at every
    // level, far fewer when the level serialises more.
    assert!(q["lost_updates"].as_u64().unwrap() * 3 < c("ONE")["lost_updates"].as_u64().unwrap());
    let rs = &g["retry_storm_quorum_eu_west_during_partition"];
    assert!(
        rs["without_backoff"]["requests"].as_u64().unwrap()
            > 10 * rs["with_backoff"]["requests"].as_u64().unwrap()
    );
    let p = &g["partitioning"];
    assert!(f(&p["add_13th_node_us_east"]["keys_moved_pct"]) < 60.0);
    assert!(f(&p["hash_mod_6_to_7_us_east_moved_pct"]) > 85.0);
}
