//! The service over real HTTP.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{small, start};
use cost_aware_eviction::flash::{Admission, FlashConfig};
use cost_aware_eviction::http::{header, send};
use cost_aware_eviction::loadtest::http_run;
use cost_aware_eviction::policy::PolicyKind;
use cost_aware_eviction::server::{ServiceConfig, LOG_LINES_KEPT};
use serde_json::{json, Value};
use std::thread;
use std::time::{Duration, Instant};

#[test]
fn an_item_travels_from_the_database_through_memory_and_flash() {
    let s = start(&small(PolicyKind::Lru));
    for id in 1..=3 {
        s.write(id, 400, 1_000);
    }
    assert_eq!((s.read(1), s.read(1)), ("db".into(), "memory".into()));
    assert_eq!((s.read(2), s.read(3)), ("db".into(), "db".into()));
    // 400 + 400 + 400 bytes do not fit in 1,000: item 1 moved to flash.
    assert_eq!(
        s.json("/inspect/1"),
        json!({"id": 1, "memory": false, "flash": true, "db_version": 2})
    );
    assert_eq!((s.read(1), s.read(1)), ("flash".into(), "memory".into()));
    // Coming back pushed item 2 out; item 1 itself stays in flash as well.
    assert_eq!(s.json("/inspect/1")["flash"], true);
    assert_eq!(s.metric("cae_flash_written_bytes_total", ""), 800.0);
    assert_eq!(s.metric("cae_reads_total", "flash"), 1.0);
    assert_eq!(s.metric("cae_db_seconds_total", "spent"), 0.003);
    assert_eq!(s.metric("cae_db_seconds_total", "saved"), 0.003);
}

#[test]
fn a_write_replaces_the_value_in_every_tier() {
    let s = start(&small(PolicyKind::S3Fifo));
    for id in 1..=3 {
        s.write(id, 400, 1_000);
        s.read(id);
    }
    assert_eq!(s.json("/inspect/1")["flash"], true);
    assert_eq!(s.write(1, 5, 1_000)["version"], 3);
    assert_eq!(
        s.json("/inspect/1"),
        json!({"id": 1, "memory": false, "flash": false, "db_version": 3})
    );
    let (_, headers, body) = s.call("GET", "/items/1", "");
    assert_eq!(body, "xxxxx");
    assert_eq!(header(&headers, "x-item-version"), Some("3"));
    assert_eq!(header(&headers, "x-cache-source"), Some("db"));
}

#[test]
fn gdsf_keeps_the_slow_item_and_lru_keeps_the_last_one() {
    for (kind, kept) in [(PolicyKind::Gdsf, true), (PolicyKind::Lru, false)] {
        let mut cfg = small(kind);
        cfg.flash = None;
        let s = start(&cfg);
        s.write(1, 600, 2_000_000); // 2 s to rebuild
        s.read(1);
        for id in 2..=6 {
            s.write(id, 600, 1_000); // 1 ms
            s.read(id);
        }
        let in_memory = s.json("/inspect/1")["memory"].as_bool();
        assert_eq!(in_memory, Some(kept), "{}", kind.as_str());
    }
}

#[test]
fn hits_take_exclusive_locks_only_for_policies_that_reorder() {
    for kind in PolicyKind::ALL {
        let s = start(&ServiceConfig {
            policy: kind,
            ..ServiceConfig::default()
        });
        for _ in 0..11 {
            s.read(7);
        }
        let reorders = !matches!(kind, PolicyKind::Sieve | PolicyKind::S3Fifo);
        let exclusive = if reorders { 10.0 } else { 0.0 };
        assert_eq!(s.metric("cae_hit_locks_total", "shared"), 10.0);
        assert_eq!(
            s.metric("cae_hit_locks_total", "exclusive"),
            exclusive,
            "{}",
            kind.as_str()
        );
        // SIEVE sets one bit once, S3-FIFO counts to three.
        let writes = match kind {
            PolicyKind::Sieve => 1.0,
            PolicyKind::S3Fifo => 3.0,
            _ => 0.0,
        };
        assert_eq!(s.metric("cae_hit_counter_writes_total", ""), writes);
        assert_eq!(s.json("/policy")["policy"], kind.as_str());
    }
}

#[test]
fn the_write_budget_refills_with_the_clock() {
    let mut cfg = small(PolicyKind::Lru);
    cfg.flash = Some(FlashConfig {
        capacity: 100_000,
        admission: Admission::All,
        budget_per_day: Some(24 * 1_000), // 1,000 bytes an hour
        remember: 0,
    });
    let s = start(&cfg);
    for id in 1..=5 {
        s.write(id, 900, 1_000);
        s.read(id); // each one pushes the one before it out
    }
    assert_eq!(
        s.metric("cae_flash_offers_total", "result=\"written\""),
        1.0
    );
    assert_eq!(s.metric("cae_flash_offers_total", "over_budget"), 3.0);
    let (status, _, body) = s.call("POST", "/admin/clock/advance?ms=3600000", "");
    assert_eq!((status, body.as_str()), (200, "{\"advanced_ms\":3600000}"));
    s.write(6, 900, 1_000);
    s.read(6);
    assert_eq!(
        s.metric("cae_flash_offers_total", "result=\"written\""),
        2.0
    );
}

#[test]
fn a_hit_does_not_wait_for_another_items_slow_query() {
    let mut cfg = small(PolicyKind::Lru);
    cfg.wait_for_db = true;
    let s = start(&cfg);
    s.write(1, 10, 1);
    s.read(1);
    s.write(2, 10, 1_500_000);
    thread::scope(|scope| {
        let slow = scope.spawn(|| s.read(2));
        thread::sleep(Duration::from_millis(100));
        let t = Instant::now();
        assert_eq!(s.read(1), "memory");
        assert!(t.elapsed() < Duration::from_secs(1), "{:?}", t.elapsed());
        assert_eq!(slow.join().expect("slow read"), "db");
    });
}

#[test]
fn request_ids_logs_and_labels() {
    let s = start(&small(PolicyKind::Sieve));
    let addr = s.server.addr();
    let ask = |target: &str, id: &str| send(addr, "GET", target, &[("x-request-id", id)], "");
    let (_, headers, _) = ask("/items/5", "abc-1").expect("request");
    assert_eq!(header(&headers, "x-request-id"), Some("abc-1"));
    // An id that could forge a log line is replaced.
    let (_, headers, _) = ask("/items/0", "a\",\"b").expect("request");
    assert_eq!(header(&headers, "x-request-id"), Some("req-1"));
    let lines: Vec<Value> = s
        .service
        .recent_logs()
        .iter()
        .map(|l| serde_json::from_str(l).expect("a JSON line"))
        .collect();
    assert_eq!(lines.len(), 2);
    assert_eq!(lines[0]["request_id"], "abc-1");
    assert_eq!(
        (&lines[0]["source"], &lines[0]["level"]),
        (&json!("db"), &json!("info"))
    );
    assert_eq!(
        (&lines[1]["status"], &lines[1]["level"]),
        (&json!(404), &json!("warn"))
    );

    for i in 0..300 {
        s.call("GET", &format!("/random-{i}"), "");
    }
    assert_eq!(s.service.recent_logs().len(), LOG_LINES_KEPT);
    let page = s.call("GET", "/metrics", "").2;
    let series = page
        .lines()
        .filter(|l| l.starts_with("cae_http_requests_total{"));
    assert_eq!(series.count(), 3, "items 200, items 404 and other 404");
    assert_eq!(
        s.metric("cae_http_requests_total", "endpoint=\"other\""),
        300.0
    );
}

#[test]
fn a_small_load_run_is_correct_for_every_policy() {
    for kind in PolicyKind::ALL {
        let r = http_run(kind, 4, 150).expect("run");
        assert!(r.is_correct(), "{}: {r:?}", kind.as_str());
        assert_eq!(r.reads + r.writes + r.missing, 600);
    }
}
