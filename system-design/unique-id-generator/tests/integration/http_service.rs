//! The ID service over real HTTP on 127.0.0.1.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{get, header, ids, start};
use idgen::http::send;
use idgen::snowflake::{decompose, TUTORIAL_EPOCH_MS};
use idgen::ulid::Ulid;
use idgen::uuid::Uuid;
use std::collections::HashSet;
use std::io::{Read, Write};
use std::net::TcpStream;
use std::thread;

#[test]
fn healthz_reports_the_node_numbers() {
    let svc = start(2, 11, 100);
    let (status, headers, body) = get(svc.addr(), "/healthz");
    assert_eq!(status, 200);
    assert_eq!(header(&headers, "content-type"), Some("application/json"));
    assert_eq!(
        body,
        serde_json::json!({"status": "ok", "datacenter": 2, "worker": 11})
    );
}

/// `/snowflake?count=N` returns N increasing IDs as strings, and
/// `/snowflake/<id>` explains each one.
#[test]
fn snowflake_ids_increase_and_explain_themselves() {
    let svc = start(1, 7, 100);
    let batch = ids(svc.addr(), "/snowflake?count=5");
    assert_eq!(batch.len(), 5);
    let nums: Vec<u64> = batch.iter().map(|s| s.parse().unwrap()).collect();
    assert!(nums.windows(2).all(|w| w[0] < w[1]));
    let (status, _, body) = get(svc.addr(), &format!("/snowflake/{}", batch[4]));
    assert_eq!(status, 200);
    assert_eq!(body["datacenter"], 1);
    assert_eq!(body["worker"], 7);
    assert_eq!(body["sequence"], 4);
    assert_eq!(body["timestamp_ms"], 86_400_000);
    assert_eq!(body["unix_ms"], TUTORIAL_EPOCH_MS + 86_400_000);
}

/// Every endpoint's IDs are well formed: UUID versions and variant, ULIDs
/// in order and on the service clock, tickets odd/even from the pair.
#[test]
fn every_endpoint_returns_well_formed_ids() {
    let svc = start(0, 0, 10);
    for s in ids(svc.addr(), "/uuid/v4?count=20") {
        let u = Uuid::parse(&s).unwrap();
        assert_eq!((u.version(), u.is_rfc_variant()), (4, true));
    }
    let now = TUTORIAL_EPOCH_MS + 86_400_000;
    for s in ids(svc.addr(), "/uuid/v7?count=20") {
        let u = Uuid::parse(&s).unwrap();
        assert_eq!((u.version(), u.timestamp_ms()), (7, Some(now)));
    }
    let ulids = ids(svc.addr(), "/ulid?count=20");
    assert!(
        ulids.windows(2).all(|w| w[0] < w[1]),
        "monotonic within the millisecond"
    );
    assert!(ulids
        .iter()
        .all(|s| Ulid::parse(s).unwrap().timestamp_ms() == now));
    let tickets: Vec<u64> = ids(svc.addr(), "/ticket?count=25")
        .iter()
        .map(|s| s.parse().unwrap())
        .collect();
    // Segment size 10: the first ten from A (odd), the next ten from B (even).
    assert_eq!(&tickets[..3], &[1, 3, 5]);
    assert_eq!(&tickets[10..13], &[2, 4, 6]);
    assert_eq!(tickets.iter().collect::<HashSet<_>>().len(), 25);
}

/// Eight clients hammering `/snowflake` at once from their own threads get
/// 8 x 25 x 40 = 8,000 distinct IDs. The clock never moves on its own, so
/// the generator rolls into later milliseconds only by waiting out full
/// ones on the fake clock, exactly as a real server would.
#[test]
fn concurrent_clients_never_get_the_same_id() {
    let svc = start(1, 1, 100);
    let addr = svc.addr();
    let handles: Vec<_> = (0..8)
        .map(|_| {
            thread::spawn(move || {
                (0..25)
                    .flat_map(|_| ids(addr, "/snowflake?count=40"))
                    .collect::<Vec<_>>()
            })
        })
        .collect();
    let mut all = HashSet::new();
    for h in handles {
        for id in h.join().unwrap() {
            assert!(all.insert(id), "duplicate ID handed out");
        }
    }
    assert_eq!(all.len(), 8_000);
    // 8,000 IDs need two full milliseconds and part of a third.
    let max = all.iter().map(|s| s.parse::<u64>().unwrap()).max().unwrap();
    assert_eq!(decompose(max).timestamp_ms, 86_400_000 + 1);
    assert_eq!(svc.clock.slept_ms(), 1);
}

/// When the clock steps back the service answers 503 with Retry-After
/// instead of risking a duplicate, and recovers once the clock catches up.
#[test]
fn clock_step_back_is_a_503_until_the_clock_catches_up() {
    let svc = start(1, 7, 100);
    let before: u64 = ids(svc.addr(), "/snowflake")[0].parse().unwrap();
    svc.clock.rewind(2_500);
    let (status, headers, body) = get(svc.addr(), "/snowflake");
    assert_eq!(status, 503);
    assert_eq!(
        header(&headers, "retry-after"),
        Some("3"),
        "2.5 s rounded up"
    );
    assert!(body["error"]
        .as_str()
        .unwrap()
        .contains("clock moved backwards by 2500 ms"));
    // Other schemes do not depend on Snowflake's state and keep working.
    assert_eq!(ids(svc.addr(), "/uuid/v4").len(), 1);
    svc.clock.advance(2_501);
    let after: u64 = ids(svc.addr(), "/snowflake")[0].parse().unwrap();
    assert!(after > before);
}

/// With both ticket servers down, `/ticket` keeps serving from the cached
/// segments, then answers 503, and recovers when a server comes back.
#[test]
fn ticket_outage_is_hidden_until_the_cache_runs_dry() {
    let svc = start(1, 7, 10); // segment size 10, prefetch at 2 left
    assert_eq!(ids(svc.addr(), "/ticket?count=8").len(), 8);
    {
        let mut t = svc.service.tickets();
        t.source_mut().set_up("A", false);
        t.source_mut().set_up("B", false);
        assert_eq!(
            t.cached(),
            12,
            "2 left in the first segment + 10 prefetched"
        );
    }
    assert_eq!(ids(svc.addr(), "/ticket?count=12").len(), 12);
    let (status, headers, body) = get(svc.addr(), "/ticket");
    assert_eq!(status, 503);
    assert_eq!(header(&headers, "retry-after"), Some("1"));
    assert_eq!(body["error"], "all ticket servers are unavailable");
    svc.service.tickets().source_mut().set_up("B", true);
    let id: u64 = ids(svc.addr(), "/ticket")[0].parse().unwrap();
    assert_eq!(id % 2, 0, "B hands out even tickets");
}

#[test]
fn bad_requests_get_the_right_status() {
    let svc = start(1, 7, 100);
    let addr = svc.addr();
    for target in [
        "/snowflake?count=0",
        "/snowflake?count=1001",
        "/uuid/v4?count=abc",
        "/snowflake/xyz",
        "/snowflake/-1",
    ] {
        let (status, _, body) = get(addr, target);
        assert_eq!(status, 400, "{target}");
        assert!(body["error"].is_string());
    }
    assert_eq!(get(addr, "/nope").0, 404);
    assert_eq!(get(addr, "/uuid/v5").0, 404);
    let (status, headers, _) = send(addr, "POST", "/snowflake", &[], "{}").unwrap();
    assert_eq!(status, 405);
    assert_eq!(header(&headers, "allow"), Some("GET"));
    // count=1000 is the largest allowed batch.
    assert_eq!(ids(addr, "/uuid/v7?count=1000").len(), 1000);
}

/// A malformed request line gets a 400 from the HTTP layer instead of
/// killing the connection thread or the server.
#[test]
fn malformed_http_gets_400_and_the_server_keeps_serving() {
    let svc = start(1, 7, 100);
    let mut s = TcpStream::connect(svc.addr()).unwrap();
    s.write_all(b"GARBAGE\r\n\r\n").unwrap();
    let mut raw = String::new();
    s.read_to_string(&mut raw).unwrap();
    assert!(raw.starts_with("HTTP/1.1 400 Bad Request"), "{raw}");
    assert_eq!(get(svc.addr(), "/healthz").0, 200);
}

/// Two service instances with different worker numbers, on the same clock
/// instant, never hand out the same Snowflake ID, and their IDs sort by time
/// first: the property that lets a fleet run without coordination.
#[test]
fn two_instances_with_different_workers_never_collide() {
    let a = start(1, 1, 100);
    let b = start(1, 2, 100);
    let mut all = HashSet::new();
    for round in 0..3 {
        for svc in [&a, &b] {
            for id in ids(svc.addr(), "/snowflake?count=100") {
                assert!(all.insert(id));
            }
            if round == 1 {
                svc.clock.advance(1);
            }
        }
    }
    assert_eq!(all.len(), 600);
}
