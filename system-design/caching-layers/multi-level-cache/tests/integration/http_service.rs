//! The cache service over real HTTP.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{
    get_json, header, metric, parse, read, req, req_body, start, test_config, wait_until, write,
};
use multi_level_cache::fleet::FleetConfig;
use multi_level_cache::l1::L1Config;
use std::thread;

#[test]
fn health_and_the_read_path_through_three_levels() {
    let r = start(test_config());
    let addr = r.addr();
    let (s, v) = get_json(addr, "/health");
    assert_eq!((s, v["status"].as_str()), (200, Some("ok")));
    // First read: nobody has it, so the database answers and fills L2 and
    // this instance's L1.
    let (s, h, body) = req(addr, "GET", "/items/42?instance=0");
    assert_eq!(s, 200, "{body}");
    let v = parse(&body);
    assert_eq!(v["value"], "item-42 v1");
    assert_eq!(v["version"], 1);
    assert_eq!(header(&h, "x-cache-source"), Some("db"));
    // Same instance again: L1.
    assert_eq!(read(addr, 42, 0), (200, 1, "l1".into()));
    // Another instance: its own L1 is empty, L2 has it.
    assert_eq!(read(addr, 42, 1), (200, 1, "l2".into()));
    assert_eq!(read(addr, 42, 1), (200, 1, "l1".into()));
    assert_eq!(
        r.svc.fleet().db().reads(),
        1,
        "one database read for four reads"
    );
    // /inspect shows where the value lives.
    let (_, v) = get_json(addr, "/inspect/42");
    assert_eq!(v["db"]["version"], 1);
    let owners: Vec<_> = v["l2"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|n| n["owner"] == true)
        .collect();
    assert_eq!(owners.len(), 2, "two copies: {v}");
    assert!(owners.iter().all(|n| n["version"] == 1), "{v}");
    let l1: Vec<_> = v["l1"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["version"].clone())
        .collect();
    assert_eq!(
        l1,
        vec![
            1.into(),
            1.into(),
            serde_json::Value::Null,
            serde_json::Value::Null
        ]
    );
}

/// A write goes to the database and L2, then an invalidation reaches every
/// other instance's L1; the writer keeps its own write (read your writes).
#[test]
fn a_write_invalidates_every_other_instance() {
    let r = start(test_config());
    let addr = r.addr();
    for i in 0..4 {
        read(addr, 7, i);
    }
    let v = write(addr, 7, 2, "item-7 v2");
    assert_eq!(v, 2);
    assert_eq!(
        read(addr, 7, 2),
        (200, 2, "l1".into()),
        "the writer reads its write"
    );
    for i in [0, 1, 3] {
        assert_eq!(read(addr, 7, i), (200, 2, "l2".into()), "instance {i}");
    }
    let (_, body) = req_body(addr, "GET", "/metrics", "");
    assert_eq!(
        metric(&body, "mlc_invalidations_total{event=\"published\"}"),
        1
    );
    assert_eq!(
        metric(&body, "mlc_invalidations_total{event=\"delivered\"}"),
        3
    );
    assert_eq!(
        metric(&body, "mlc_invalidations_total{event=\"applied\"}"),
        3
    );
}

/// A lost invalidation leaves one instance stale, but only until its L1
/// TTL (10 s +-10%): the bound the design relies on.
#[test]
fn a_lost_invalidation_is_stale_only_until_the_l1_ttl() {
    let r = start(test_config());
    let addr = r.addr();
    read(addr, 9, 0);
    read(addr, 9, 3);
    let (s, _, _) = req(addr, "POST", "/admin/bus/drop?instance=3&count=1");
    assert_eq!(s, 200);
    let (s, b) = req_body(addr, "PUT", "/items/9?instance=0", "item-9 v2");
    assert_eq!(s, 200);
    assert_eq!(parse(&b)["invalidations_lost"], 1);
    assert_eq!(
        read(addr, 9, 3),
        (200, 1, "l1".into()),
        "instance 3 never heard of the write"
    );
    assert_eq!(read(addr, 9, 1), (200, 2, "l2".into()), "the others see it");
    // 11 s later (past 10 s + 10% jitter) the stale entry has expired.
    req(addr, "POST", "/admin/clock/advance?ms=11001");
    assert_eq!(read(addr, 9, 3), (200, 2, "l2".into()));
}

/// A missing id is cached as "not found" in both levels, and a later
/// create is visible at once everywhere (the write replaces the negative
/// entry in L2 and invalidates the negative entries in L1).
#[test]
fn negative_entries_and_a_created_item() {
    let r = start(test_config());
    let addr = r.addr();
    for i in 0..4 {
        let (s, _, b) = req(addr, "GET", &format!("/items/5000001?instance={i}"));
        assert_eq!(s, 404, "{b}");
    }
    assert_eq!(
        r.svc.fleet().db().reads(),
        1,
        "the other three found the L2 negative entry"
    );
    let (s, h, _) = req(addr, "GET", "/items/5000001?instance=0");
    assert_eq!((s, header(&h, "x-cache-source")), (404, Some("l1")));
    assert_eq!(write(addr, 5_000_001, 1, "new item"), 1);
    for i in 0..4 {
        let (s, v) = get_json(addr, &format!("/items/5000001?instance={i}"));
        assert_eq!(
            (s, v["value"].as_str()),
            (200, Some("new item")),
            "instance {i}"
        );
    }
}

/// One L2 node dies: L1 keeps answering hot keys without touching L2, the
/// second copy answers the rest, and nothing errors.
#[test]
fn an_l2_node_failure_is_absorbed_by_l1_and_the_second_copy() {
    let r = start(test_config());
    let addr = r.addr();
    for id in 1..=60 {
        read(addr, id, 0);
    }
    let db_before = r.svc.fleet().db().reads();
    let (s, _, b) = req(addr, "POST", "/admin/l2/fail?node=0");
    assert_eq!(s, 200, "{b}");
    assert_eq!(parse(&b)["up"], false);
    for id in 1..=60 {
        assert_eq!(
            read(addr, id, 0),
            (200, 1, "l1".into()),
            "L1 absorbs reads of {id}"
        );
    }
    // Another instance: L2 answers from the surviving copies.
    for id in 1..=60 {
        let (s, v, src) = read(addr, id, 1);
        assert_eq!((s, v), (200, 1));
        assert_eq!(src, "l2", "id {id}");
    }
    assert_eq!(r.svc.fleet().db().reads(), db_before, "no database reads");
    let (_, m) = req_body(addr, "GET", "/metrics", "");
    assert_eq!(metric(&m, "mlc_l2_node_up{node=\"0\"}"), 0);
    // Back, empty: its keys are refilled from the other copy or the database.
    req(addr, "POST", "/admin/l2/recover?node=0");
    let (_, m) = req_body(addr, "GET", "/metrics", "");
    assert_eq!(metric(&m, "mlc_l2_node_up{node=\"0\"}"), 1);
    assert_eq!(
        metric(&m, "mlc_l2_entries{node=\"0\"}"),
        0,
        "it rejoins empty, never with old data"
    );
}

/// Ten concurrent misses of the same key on one instance make one
/// database query; the other nine wait for it (request coalescing).
#[test]
fn concurrent_misses_on_one_instance_make_one_database_query() {
    let r = start(test_config());
    let addr = r.addr();
    req(addr, "POST", "/admin/db/hold");
    let callers: Vec<_> = (0..10)
        .map(|_| thread::spawn(move || get_json(addr, "/items/77?instance=2")))
        .collect();
    let svc = r.svc.clone();
    wait_until("one leader and nine waiters", || {
        svc.fleet().flights(2).waiting() == 9
    });
    req(addr, "POST", "/admin/db/release");
    let results: Vec<_> = callers.into_iter().map(|c| c.join().unwrap()).collect();
    assert!(results.iter().all(|(s, v)| *s == 200 && v["version"] == 1));
    assert_eq!(
        results
            .iter()
            .filter(|(_, v)| v["coalesced"] == true)
            .count(),
        9
    );
    assert_eq!(r.svc.fleet().db().reads(), 1);
    let (_, m) = req_body(addr, "GET", "/metrics", "");
    assert_eq!(metric(&m, "mlc_coalesced_reads_total"), 9);
    assert_eq!(metric(&m, "mlc_db_queries_total"), 1);
}

/// Without coalescing the same burst makes ten database queries.
#[test]
fn without_coalescing_every_miss_reaches_the_database() {
    let r = start(FleetConfig {
        coalesce: false,
        ..test_config()
    });
    let addr = r.addr();
    req(addr, "POST", "/admin/db/hold");
    let callers: Vec<_> = (0..10)
        .map(|_| thread::spawn(move || get_json(addr, "/items/77?instance=2").0))
        .collect();
    let svc = r.svc.clone();
    wait_until("ten requests in flight", || svc.fleet().db_waiting() == 10);
    req(addr, "POST", "/admin/db/release");
    for c in callers {
        assert_eq!(c.join().unwrap(), 200);
    }
    assert_eq!(r.svc.fleet().db().reads(), 10);
}

#[test]
fn errors_and_methods() {
    let r = start(FleetConfig {
        l1: Some(L1Config {
            capacity: 10,
            ..L1Config::default()
        }),
        ..test_config()
    });
    let addr = r.addr();
    for (method, target, status) in [
        ("GET", "/items/0", 400),
        ("GET", "/items/abc", 400),
        ("GET", "/items/1?instance=9", 400),
        ("DELETE", "/items/1", 405),
        ("POST", "/health", 405),
        ("GET", "/admin/db/hold", 405),
        ("POST", "/admin/l2/fail?node=99", 400),
        ("POST", "/admin/nothing", 404),
        ("GET", "/nothing", 404),
    ] {
        let (s, _, b) = req(addr, method, target);
        assert_eq!(s, status, "{method} {target}: {b}");
    }
    let (s, b) = req_body(addr, "PUT", "/items/1", "");
    assert_eq!(s, 400, "{b}");
    let big = "x".repeat(64 * 1024 + 1);
    let (s, _) = req_body(addr, "PUT", "/items/1", &big);
    assert_eq!(s, 400);
    let (_, h, _) = req(addr, "DELETE", "/items/1");
    assert_eq!(header(&h, "allow"), Some("GET, PUT"));
}
