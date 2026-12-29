//! The key-value service over real HTTP: every level from both regions, a
//! partition, a crash, session tokens, concurrent clients and errors.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{admin, get, header, metric, parse, put, quiet, req, start};
use cap_consistency_levels::cluster::ClusterConfig;
use cap_consistency_levels::http::send;
use std::thread;

const LEVELS: [&str; 4] = ["one", "local_quorum", "quorum", "all"];
const REGIONS: [&str; 2] = ["us-east", "eu-west"];

#[test]
fn health() {
    let r = start(quiet());
    let (s, _, b) = req(r.addr(), "GET", "/health");
    assert_eq!((s, b.as_str()), (200, "{\"status\":\"ok\"}"));
}

#[test]
fn every_level_from_both_regions_once_replication_has_settled() {
    let r = start(quiet());
    let a = r.addr();
    for (i, wcl) in LEVELS.iter().enumerate() {
        let region = REGIONS[i % 2];
        let value = format!("v-{wcl}");
        let (s, w) = put(a, &format!("/kv/k?cl={wcl}&region={region}"), &value);
        assert_eq!(s, 200, "{w}");
        assert_eq!(w["outcome"], "ok");
        assert_eq!(w["cl"], *wcl);
        // Let the write reach every replica (the cross-region hop is ~37 ms).
        admin(a, "/admin/clock/advance?ms=500");
        for rcl in LEVELS {
            for rr in REGIONS {
                let (s, v) = get(a, &format!("/kv/k?cl={rcl}&region={rr}"));
                assert_eq!(s, 200, "{rcl} {rr}: {v}");
                assert_eq!(v["value"], value.as_str(), "{rcl} {rr}");
                assert_eq!(v["siblings"].as_array().unwrap().len(), 1);
            }
        }
    }
    let (s, v) = get(a, "/replicas/k");
    assert_eq!(s, 200);
    assert_eq!(v["converged"], true);
    assert_eq!(
        v["home"].as_array().unwrap().len(),
        5,
        "rf = [3, 2]: every node holds every key"
    );
    for n in v["nodes"].as_array().unwrap() {
        assert_eq!(n["versions"][0]["value"], "v-all", "{n}");
    }
}

#[test]
fn levels_cost_what_their_replicas_cost() {
    // PACELC's "else": without a partition, LOCAL_QUORUM stays in the
    // region; QUORUM from eu-west and ALL anywhere wait for the other side.
    let r = start(quiet());
    let a = r.addr();
    put(a, "/kv/k?cl=all", "v");
    let lat = |cl: &str, region: &str| {
        let (_, v) = get(a, &format!("/kv/k?cl={cl}&region={region}"));
        v["latency_ms"].as_f64().unwrap()
    };
    assert!(lat("one", "eu-west") < 10.0);
    assert!(lat("local_quorum", "eu-west") < 10.0);
    assert!(lat("quorum", "us-east") < 10.0, "3 replicas in us-east");
    assert!(
        lat("quorum", "eu-west") > 60.0,
        "eu-west has only 2 of the 3 needed"
    );
    assert!(lat("all", "us-east") > 60.0);
}

#[test]
fn a_partition_times_out_then_refuses_quorum_in_the_minority_and_heals() {
    let r = start(quiet());
    let a = r.addr();
    assert_eq!(put(a, "/kv/k?cl=all", "v1").0, 200);
    let p = admin(a, "/admin/partition");
    assert_eq!(p["partitioned"], true);
    assert_eq!(p["failure_detector_lag_ms"], 1000);
    // The failure detector has not noticed: eu-west's coordinator sends to
    // everyone and waits for its timeout. The outcome is unknown.
    let (s, v) = put(a, "/kv/k?cl=quorum&region=eu-west", "v2");
    assert_eq!(s, 504, "{v}");
    assert_eq!(v["outcome"], "timeout");
    assert!(v["error"].as_str().unwrap().contains("may or may not"));
    // Now it has: QUORUM fails fast in eu-west, ONE and LOCAL_QUORUM work.
    admin(a, "/admin/clock/advance?ms=1000");
    let (s, v) = put(a, "/kv/k?cl=quorum&region=eu-west", "v3");
    assert_eq!(
        (s, v["outcome"].as_str()),
        (503, Some("unavailable")),
        "{v}"
    );
    let (s, v) = put(a, "/kv/k?cl=one&region=eu-west", "v4");
    assert_eq!(s, 200, "{v}");
    let (s, v) = get(a, "/kv/k?cl=local_quorum&region=eu-west");
    assert_eq!((s, v["value"].as_str()), (200, Some("v4")), "{v}");
    // us-east has the majority: QUORUM works there, and does not see v4.
    let (s, v) = put(a, "/kv/k?cl=quorum&region=us-east", "v5");
    assert_eq!(s, 200, "{v}");
    let (_, v) = get(a, "/kv/k?cl=quorum&region=us-east");
    assert_eq!(v["value"], "v5");
    assert_eq!(get(a, "/kv/k?cl=all").0, 503);
    let (_, rep) = get(a, "/replicas/k");
    assert_eq!(rep["converged"], false);
    assert_eq!(rep["partitioned"], true);
    // Heal: hints are replayed and everyone agrees on the newest write.
    admin(a, "/admin/heal");
    admin(a, "/admin/clock/advance?ms=5000");
    let (_, rep) = get(a, "/replicas/k");
    assert_eq!(rep["converged"], true, "{rep}");
    let (s, v) = get(a, "/kv/k?cl=all&region=eu-west");
    assert_eq!((s, v["value"].as_str()), (200, Some("v5")), "{v}");
}

#[test]
fn a_custom_partition_isolates_one_node() {
    let r = start(quiet());
    let a = r.addr();
    put(a, "/kv/k?cl=all", "v1");
    admin(a, "/admin/partition?groups=0,0,0,0,1");
    admin(a, "/admin/clock/advance?ms=2000");
    // b1 alone: LOCAL_QUORUM in eu-west needs b0 too.
    assert_eq!(get(a, "/kv/k?cl=local_quorum&via=b1").0, 503);
    assert_eq!(get(a, "/kv/k?cl=one&via=b1").0, 200);
    // b0 still has a0..a2: QUORUM from b0 works (4 of 5 reachable).
    assert_eq!(get(a, "/kv/k?cl=quorum&via=b0").0, 200);
}

#[test]
fn a_crashed_node_catches_up_from_hints() {
    let r = start(quiet());
    let a = r.addr();
    admin(a, "/admin/crash?node=b1");
    admin(a, "/admin/clock/advance?ms=2000");
    assert_eq!(put(a, "/kv/k?cl=all", "v0").0, 503, "ALL needs b1");
    let (s, v) = put(a, "/kv/k?cl=quorum", "v1");
    assert_eq!(s, 200, "{v}");
    let (_, rep) = get(a, "/replicas/k");
    let b1 = rep["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|n| n["node"] == "b1")
        .unwrap()
        .clone();
    assert_eq!(b1["crashed"], true);
    assert!(b1["versions"].as_array().unwrap().is_empty());
    let st = admin(a, "/admin/restart?node=b1");
    assert!(st["pending_hints"].as_u64().unwrap() >= 1, "{st}");
    let st = admin(a, "/admin/clock/advance?ms=3000");
    assert_eq!(st["pending_hints"], 0, "{st}");
    let (_, rep) = get(a, "/replicas/k");
    assert_eq!(rep["converged"], true, "{rep}");
    let (s, v) = get(a, "/kv/k?cl=one&via=b1");
    assert_eq!((s, v["value"].as_str()), (200, Some("v1")));
}

#[test]
fn anti_entropy_on_demand_repairs_what_hints_missed() {
    let r = start(cluster_without_hints());
    let a = r.addr();
    admin(a, "/admin/crash?node=a2");
    admin(a, "/admin/clock/advance?ms=2000");
    for i in 0..20 {
        assert_eq!(put(a, &format!("/kv/k{i}?cl=quorum"), "v").0, 200);
    }
    admin(a, "/admin/restart?node=a2");
    admin(a, "/admin/clock/advance?ms=2000");
    let before = admin(a, "/admin/clock/advance?ms=0");
    assert_eq!(before["pending_hints"], 0);
    let mut exchanged = 0;
    for _ in 0..5 {
        let ae = admin(a, "/admin/anti-entropy");
        exchanged += ae["keys_exchanged"].as_u64().unwrap();
        if ae["divergent_keys"] == 0 {
            break;
        }
    }
    assert!(exchanged >= 20, "{exchanged}");
    for i in 0..20 {
        let (_, rep) = get(a, &format!("/replicas/k{i}"));
        assert_eq!(rep["converged"], true, "k{i}: {rep}");
    }
}

fn cluster_without_hints() -> ClusterConfig {
    ClusterConfig {
        hints: false,
        ..quiet()
    }
}

#[test]
fn the_session_token_makes_a_one_read_see_your_write() {
    let r = start(quiet());
    let a = r.addr();
    // b0 -> b1 is slow: b1 hears about writes coordinated by b0 late.
    r.svc.cluster().net.set_link_delay(3, 4, 300_000);
    let (s, h, b) = send(a, "PUT", "/kv/k?cl=one&via=b0", &[], "mine").unwrap();
    assert_eq!(s, 200, "{b}");
    let token = header(&h, "x-session-token").expect("a token").to_string();
    assert!(token.starts_with("k="), "{token}");
    // Without the token: b1 has nothing yet.
    assert_eq!(get(a, "/kv/k?cl=one&via=b1").0, 404);
    // With it: b1 waits for a replica that has the write.
    let (s, h, b) = send(
        a,
        "GET",
        "/kv/k?cl=one&via=b1",
        &[("X-Session-Token", &token)],
        "",
    )
    .unwrap();
    let v = parse(&b);
    assert_eq!((s, v["value"].as_str()), (200, Some("mine")), "{b}");
    assert!(
        v["latency_ms"].as_f64().unwrap() > 60.0,
        "it had to ask us-east: {b}"
    );
    assert_eq!(header(&h, "x-session-token"), Some(token.as_str()));
    // The token only constrains the keys in it.
    let (s, _, _) = send(
        a,
        "GET",
        "/kv/other?cl=one&via=b1",
        &[("X-Session-Token", &token)],
        "",
    )
    .unwrap();
    assert_eq!(s, 404);
}

#[test]
fn concurrent_clients_read_their_own_writes_through_tokens() {
    let r = start(quiet());
    let a = r.addr();
    let handles: Vec<_> = (0..6)
        .map(|c| {
            thread::spawn(move || {
                let mut token = String::new();
                for i in 0..40 {
                    let key = format!("c{c}-k{}", i % 4);
                    let cl = LEVELS[i % 4];
                    let region = REGIONS[(c + i) % 2];
                    let value = format!("c{c}-{i}");
                    let hs: Vec<(&str, &str)> = if token.is_empty() {
                        vec![]
                    } else {
                        vec![("X-Session-Token", token.as_str())]
                    };
                    let (s, h, b) = send(
                        a,
                        "PUT",
                        &format!("/kv/{key}?cl={cl}&region={region}"),
                        &hs,
                        &value,
                    )
                    .unwrap();
                    assert_eq!(s, 200, "{b}");
                    token = header(&h, "x-session-token").unwrap().to_string();
                    let other = REGIONS[(c + i + 1) % 2];
                    let hs = [("X-Session-Token", token.as_str())];
                    let (s, h, b) = send(
                        a,
                        "GET",
                        &format!("/kv/{key}?cl=one&region={other}"),
                        &hs,
                        "",
                    )
                    .unwrap();
                    assert_eq!(s, 200, "{b}");
                    assert_eq!(parse(&b)["value"], value.as_str(), "client {c} step {i}");
                    token = header(&h, "x-session-token").unwrap().to_string();
                }
            })
        })
        .collect();
    for h in handles {
        h.join().expect("client");
    }
}

#[test]
fn errors_and_request_ids() {
    let r = start(quiet());
    let a = r.addr();
    for (m, p, code) in [
        ("GET", "/kv/a%20b", 400),
        ("GET", "/kv/a%2Fb", 404),
        ("GET", "/kv/k?cl=two", 400),
        ("GET", "/kv/k?region=mars", 400),
        ("GET", "/kv/k?via=z9", 400),
        ("PUT", "/kv/k", 400),
        ("DELETE", "/kv/k", 405),
        ("POST", "/health", 405),
        ("GET", "/admin/heal", 405),
        ("POST", "/admin/nothing", 404),
        ("POST", "/admin/crash?node=q", 400),
        ("POST", "/admin/partition?groups=0,1", 400),
        ("GET", "/nope", 404),
    ] {
        let (s, _, b) = req(a, m, p);
        assert_eq!(s, code, "{m} {p}: {b}");
        assert!(parse(&b)["error"].is_string(), "{m} {p}: {b}");
    }
    let (_, h, _) = req(a, "DELETE", "/kv/k");
    assert_eq!(header(&h, "allow"), Some("GET, PUT"));
    let big = "x".repeat(64 * 1024 + 1);
    let (s, _, _) = send(a, "PUT", "/kv/k", &[], &big).unwrap();
    assert_eq!(s, 400);
    let (s, _, _) = send(a, "GET", "/kv/k", &[("X-Session-Token", "k=nonsense")], "").unwrap();
    assert_eq!(s, 400);
    let (_, h, _) = send(a, "GET", "/health", &[("X-Request-Id", "abc-123")], "").unwrap();
    assert_eq!(header(&h, "x-request-id"), Some("abc-123"));
    let (_, h, _) = send(a, "GET", "/health", &[("X-Request-Id", "bad id!")], "").unwrap();
    assert!(header(&h, "x-request-id").unwrap().starts_with("req-"));
}

#[test]
fn a_long_session_keeps_a_token_the_service_accepts() {
    let r = start(quiet());
    let a = r.addr();
    let mut token = String::new();
    for i in 0..300 {
        let hs = [("X-Session-Token", token.as_str())];
        let target = format!("/kv/item-{i:04}?cl=one");
        let (s, h, b) = send(a, "PUT", &target, &hs, "v").unwrap();
        assert_eq!(s, 200, "write {i} with {} bytes: {b}", token.len());
        token = header(&h, "x-session-token").unwrap().to_string();
    }
    assert!(token.contains("item-0299="), "{token}");
    assert!(!token.contains("item-0000="), "the oldest key made room");
}

#[test]
fn a_session_read_that_finds_no_new_enough_replica_says_why() {
    let r = start(quiet());
    let a = r.addr();
    put(a, "/kv/k?cl=all", "v1");
    admin(a, "/admin/partition");
    admin(a, "/admin/clock/advance?ms=2000");
    let (_, h, _) = send(a, "PUT", "/kv/k?cl=one", &[], "v2").unwrap();
    let token = header(&h, "x-session-token").unwrap().to_string();
    let hs = [("X-Session-Token", token.as_str())];
    let (s, _, b) = send(a, "GET", "/kv/k?cl=one&region=eu-west", &hs, "").unwrap();
    assert_eq!(s, 503);
    let e = parse(&b)["error"].as_str().unwrap().to_string();
    assert!(e.contains("session token"), "{e}");
}

#[test]
fn a_long_clock_advance_lets_other_requests_through() {
    let r = start(ClusterConfig::two_regions());
    let a = r.addr();
    for i in 0..200 {
        assert_eq!(put(a, &format!("/kv/k{i}?cl=one"), "v").0, 200);
    }
    // A scrape that shows the clock between the start and the end of one
    // advance was answered in the middle of it.
    let mut between = false;
    for _ in 0..50 {
        let clock = || {
            let (_, _, t) = req(a, "GET", "/metrics");
            metric(&t, "kv_virtual_clock_milliseconds")
        };
        let start = clock();
        let t = thread::spawn(move || admin(a, "/admin/clock/advance?ms=600000"));
        while !t.is_finished() {
            let now = clock();
            between |= now > start && now < start + 600_000;
        }
        assert_eq!(t.join().unwrap()["advanced_ms"], 600_000);
        if between {
            return;
        }
    }
    panic!("every request waited for the whole advance");
}
