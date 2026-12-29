//! Every endpoint of the service over real HTTP, and the three rebalance
//! triggers (a node added, a node drained, a node crashed) while keys stay
//! readable.
//!
//! Author: Animesh Kumar Dubey

use crate::support::*;
use partitioning_rebalancing::cluster::partition_of;
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;

#[test]
fn health_put_get_and_errors_through_the_gateway() {
    let r = start(test_config());
    let a = r.addr();
    assert_eq!(
        get_json(a, "/health"),
        (200, serde_json::json!({"status": "ok"}))
    );
    let (s, _, b) = req(a, "PUT", "/kv/user:42", "hello");
    assert_eq!(s, 200, "{b}");
    let v: serde_json::Value = serde_json::from_str(&b).unwrap();
    assert_eq!(v["key"], "user:42");
    assert_eq!(v["partition"], partition_of("user:42", 16));
    let (s, v) = get_json(a, "/kv/user:42");
    assert_eq!(s, 200);
    assert_eq!(v["value"], "hello");
    // Preloaded keys are there.
    assert_eq!(get_json(a, "/kv/key:00007").0, 200);
    assert_eq!(get_json(a, "/kv/missing").0, 404);
    assert_eq!(req(a, "DELETE", "/kv/user:42", "").0, 405);
    assert_eq!(req(a, "POST", "/health", "").0, 405);
    assert_eq!(req(a, "GET", "/admin/nodes", "").0, 405);
    assert_eq!(req(a, "GET", "/nothing", "").0, 404);
    let (s, _, b) = req(a, "PUT", &format!("/kv/{}", "k".repeat(300)), "x");
    assert_eq!(s, 400, "{b}");
}

#[test]
fn a_node_that_does_not_lead_answers_421_with_the_leader() {
    let r = start(test_config());
    let a = r.addr();
    let (_, routing) = get_json(a, "/routing");
    let p = partition_of("user:42", 16) as usize;
    let route = &routing["routes"][p];
    let leader = route["replicas"][0].as_str().unwrap().to_string();
    let epoch = route["epoch"].as_u64().unwrap();
    let other = ["n1", "n2", "n3", "n4"]
        .into_iter()
        .find(|n| !route["replicas"].as_array().unwrap().iter().any(|x| x == n))
        .unwrap();
    let (s, h, b) = req_h(
        a,
        "PUT",
        &format!("/node/{other}/kv/user:42"),
        &[("X-Epoch", "0")],
        "v",
    );
    assert_eq!(s, 421, "{b}");
    assert_eq!(header(&h, "x-leader"), Some(leader.as_str()));
    assert_eq!(header(&h, "x-epoch"), Some(epoch.to_string().as_str()));
    // Following the redirect works.
    let e = epoch.to_string();
    let (s, _, b) = req_h(
        a,
        "PUT",
        &format!("/node/{leader}/kv/user:42"),
        &[("X-Epoch", &e)],
        "v",
    );
    assert_eq!(s, 200, "{b}");
    let (s, _, b) = req_h(
        a,
        "GET",
        &format!("/node/{leader}/kv/user:42"),
        &[("X-Epoch", &e)],
        "",
    );
    assert_eq!(s, 200);
    assert!(b.contains("\"value\":\"v\""), "{b}");
    // Bad input.
    assert_eq!(req_h(a, "GET", "/node/nX/kv/k", &[], "").0, 400);
    assert_eq!(
        req_h(a, "GET", "/node/n1/kv/k", &[("X-Epoch", "soon")], "").0,
        400
    );
    let (s, _, b) = req_h(a, "GET", "/node/n9/kv/user:42", &[], "");
    assert_eq!(s, 503, "{b}");
    assert!(b.contains("unknown node"), "{b}");
}

#[test]
fn adding_a_node_moves_partitions_onto_it_and_keeps_every_key() {
    let r = start(test_config());
    let a = r.addr();
    let (s, _, b) = req(a, "POST", "/admin/nodes?id=5", "");
    assert_eq!(s, 202, "{b}");
    let v: serde_json::Value = serde_json::from_str(&b).unwrap();
    assert_eq!(
        v["moves_planned"], 6,
        "32 replicas over 5 nodes: n5 takes 6"
    );
    let done = wait_idle(a);
    assert_eq!(done["moves_done"], 6, "{done}");
    assert_eq!(node_stats(a, "n5")["replicas"], 6);
    let (_, stats) = get_json(a, "/stats");
    assert!(stats["replica_skew"].as_f64().unwrap() <= 1.1, "{stats}");
    for k in (0..400).step_by(7) {
        let (s, v) = get_json(a, &format!("/kv/key:{k:05}"));
        assert_eq!(s, 200, "key:{k:05} {v}");
    }
    assert_eq!(req(a, "POST", "/admin/nodes?id=5", "").0, 409);
    assert_eq!(req(a, "POST", "/admin/nodes", "").0, 400);
}

#[test]
fn writes_during_a_throttled_move_are_never_lost() {
    // Slow moves (64 KiB/s per node) so the writer overlaps every phase.
    let mut cfg = test_config();
    cfg.rebalance.bytes_per_s = Some(64 * 1024);
    let r = start(cfg);
    let a = r.addr();
    let stop = Arc::new(AtomicBool::new(false));
    let writer = {
        let stop = stop.clone();
        thread::spawn(move || {
            let mut acked: BTreeMap<String, String> = BTreeMap::new();
            let mut i = 0u64;
            while !stop.load(Ordering::Relaxed) || i < 200 {
                let key = format!("w:{:03}", i % 64);
                let value = format!("v{i}");
                let (s, _, b) = req(a, "PUT", &format!("/kv/{key}"), &value);
                assert!(s == 200 || s == 503, "unexpected {s}: {b}");
                if s == 200 {
                    acked.insert(key, value);
                }
                i += 1;
            }
            acked
        })
    };
    assert_eq!(req(a, "POST", "/admin/nodes?id=5", "").0, 202);
    wait_idle(a);
    stop.store(true, Ordering::Relaxed);
    let acked = writer.join().unwrap();
    assert!(!acked.is_empty());
    for (k, v) in &acked {
        let (s, got) = get_json(a, &format!("/kv/{k}"));
        assert_eq!(s, 200, "{k}");
        assert_eq!(
            got["value"],
            v.as_str(),
            "{k}: an acknowledged write was lost"
        );
    }
    let (_, reb) = get_json(a, "/rebalance");
    assert!(reb["moves_done"].as_u64().unwrap() >= 6, "{reb}");
}

#[test]
fn a_decommissioned_node_is_drained_to_empty() {
    let mut cfg = test_config();
    cfg.nodes = 5;
    // A slow start (a budget of 1 KiB/s), to look while it still holds data.
    cfg.rebalance.bytes_per_s = Some(1024);
    let r = start(cfg);
    let a = r.addr();
    let before = node_stats(a, "n2")["replicas"].as_u64().unwrap();
    assert!(before > 0);
    let (s, _, b) = req(a, "POST", "/admin/decommission?node=n2", "");
    assert_eq!(s, 202, "{b}");
    assert!(b.contains(&format!("\"moves_planned\":{before}")), "{b}");
    // It is not empty the moment it is asked to go.
    let n2 = node_stats(a, "n2");
    assert!(n2["replicas"].as_u64().unwrap() > 0, "{n2}");
    assert!(n2["keys"].as_u64().unwrap() > 0, "{n2}");
    assert_eq!(req(a, "POST", "/admin/nodes?id=2", "").0, 409);
    assert_eq!(req(a, "POST", "/admin/throttle?bytes_per_s=0", "").0, 202);
    wait_idle(a);
    let n2 = node_stats(a, "n2");
    for held in ["replicas", "leaders", "keys", "bytes"] {
        assert_eq!(n2[held], 0, "{n2}");
    }
    assert_eq!(n2["draining"], true);
    for k in (0..400).step_by(11) {
        assert_eq!(get_json(a, &format!("/kv/key:{k:05}")).0, 200);
    }
    assert_eq!(req(a, "POST", "/admin/decommission?node=9", "").0, 404);
}

#[test]
fn a_target_that_crashes_during_its_moves_gets_no_partition() {
    let mut cfg = test_config();
    // A move takes most of a second, so the crash falls into one.
    cfg.rebalance.bytes_per_s = Some(4 * 1024);
    let r = start(cfg);
    let a = r.addr();
    assert_eq!(req(a, "POST", "/admin/nodes?id=5", "").0, 202);
    wait_json(a, "/rebalance", |v| {
        !v["active"].as_array().unwrap().is_empty()
    });
    assert_eq!(req(a, "POST", "/admin/kill?node=5", "").0, 202);
    let held = node_stats(a, "n5")["replicas"].clone();
    // Long before n5 is declared dead its moves are given up, and said so.
    wait_json(a, "/rebalance", |v| v["moves_aborted"].as_u64() > Some(0));
    wait_json(a, "/stats", |v| {
        let n5 = &v["nodes"][4];
        assert_eq!(n5["replicas"], held, "a partition moved onto a dead node");
        n5["declared_dead"] == true
    });
    let logs = r.service.recent_logs();
    assert!(logs.iter().any(|l| l.contains("\"migration aborted\"")));
    wait_idle(a);
    let (_, routing) = get_json(a, "/routing");
    for route in routing["routes"].as_array().unwrap() {
        assert_eq!(route["replicas"].as_array().unwrap().len(), 2, "{route}");
    }
}

#[test]
fn an_unfenced_old_owner_learns_at_its_next_refresh() {
    let mut cfg = test_config();
    cfg.cluster.fenced = false;
    let r = start(cfg);
    let a = r.addr();
    let owners = |a| {
        let (_, v) = get_json(a, "/routing");
        let routes = v["routes"].as_array().unwrap().clone();
        routes
            .iter()
            .map(|r| r["replicas"][0].as_str().unwrap().to_string())
            .collect::<Vec<_>>()
    };
    let before = owners(a);
    assert_eq!(req(a, "POST", "/admin/nodes?id=5", "").0, 202);
    wait_idle(a);
    let after = owners(a);
    let p = (0..16).find(|&p| after[p] == "n5").expect("n5 leads one");
    let key = (0..1_000)
        .map(|i| format!("k{i}"))
        .find(|k| partition_of(k, 16) == p as u32)
        .unwrap();
    // The lost write needs the old owner not to know; after a refresh it
    // redirects like a fenced one.
    let old = format!("/node/{}/kv/{key}", before[p]);
    let t0 = std::time::Instant::now();
    while req(a, "PUT", &old, "x").0 != 421 {
        assert!(t0.elapsed().as_secs() < 60, "the old owner never learns");
        thread::sleep(std::time::Duration::from_millis(20));
    }
}

#[test]
fn a_crashed_node_is_declared_dead_and_its_partitions_recover() {
    let r = start(test_config());
    let a = r.addr();
    let (s, _, b) = req(a, "POST", "/admin/kill?node=3", "");
    assert_eq!(s, 202, "{b}");
    // Detected after the failure timeout (3 s of the service's clock).
    wait_json(a, "/stats", |v| {
        v["nodes"]
            .as_array()
            .unwrap()
            .iter()
            .any(|n| n["node"] == "n3" && n["declared_dead"] == true)
    });
    let done = wait_idle(a);
    assert!(done["promotions"].as_u64().unwrap() > 0, "{done}");
    let (_, routing) = get_json(a, "/routing");
    for route in routing["routes"].as_array().unwrap() {
        let reps = route["replicas"].as_array().unwrap();
        assert_eq!(reps.len(), 2, "{route}");
        assert!(!reps.iter().any(|n| n == "n3"), "{route}");
    }
    for k in (0..400).step_by(13) {
        assert_eq!(get_json(a, &format!("/kv/key:{k:05}")).0, 200);
    }
    assert_eq!(req(a, "POST", "/admin/kill?node=8", "").0, 404);
    let (_, _, m) = req(a, "GET", "/metrics", "");
    assert!(m.contains("pr_node_up{node=\"n3\"} 0\n"), "{m}");
    // A new process under the old id comes back empty and is filled again.
    assert_eq!(req(a, "POST", "/admin/nodes?id=3", "").0, 202);
    wait_idle(a);
    assert_eq!(node_stats(a, "n3")["replicas"], 8);
    for k in (0..400).step_by(13) {
        assert_eq!(get_json(a, &format!("/kv/key:{k:05}")).0, 200);
    }
}

#[test]
fn the_throttle_can_be_changed_at_run_time() {
    let r = start(test_config());
    let a = r.addr();
    assert_eq!(
        get_json(a, "/rebalance").1["throttle_bytes_per_s"],
        serde_json::Value::Null
    );
    assert_eq!(
        req(a, "POST", "/admin/throttle?bytes_per_s=1000", "").0,
        202
    );
    assert_eq!(get_json(a, "/rebalance").1["throttle_bytes_per_s"], 1000);
    assert_eq!(
        req(a, "POST", "/admin/throttle?bytes_per_s=lots", "").0,
        400
    );
    assert_eq!(req(a, "POST", "/admin/reboot", "").0, 404);
}
