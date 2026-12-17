//! The gateway over real HTTP.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{get_json, header, pool, req, start, test_config, wait_pool};
use std::thread;

#[test]
fn health_route_and_a_simple_call() {
    let r = start(test_config());
    let (s, v) = get_json(r.addr(), "/health");
    assert_eq!((s, v["status"].as_str()), (200, Some("ok")));
    let (s, v) = get_json(r.addr(), "/call/a?tenant=acme");
    assert_eq!(s, 200);
    assert_eq!(
        (v["dep"].as_str(), v["tenant"].as_str()),
        (Some("a"), Some("acme"))
    );
    let (s, v) = get_json(r.addr(), "/route?tenant=acme");
    assert_eq!(s, 200);
    assert_eq!(v["shard"].as_array().unwrap().len(), 2);
    assert_eq!(v["combinations"], 28);
    let (_, again) = get_json(r.addr(), "/route?tenant=acme");
    assert_eq!(
        v, again,
        "the same tenant always gets the same shard and cell"
    );
}

/// The core promise: a hung dependency fills its own pool and queue, then
/// is rejected at once, while the other dependencies keep answering.
#[test]
fn a_hung_dependency_fills_only_its_own_pool() {
    let r = start(test_config());
    let addr = r.addr();
    let (s, _, _) = req(addr, "POST", "/admin/hold?dep=c");
    assert_eq!(s, 200);
    // 4 running + 2 queued, from 6 different tenants (cap is 2 of 4 each).
    let callers: Vec<_> = (0..6)
        .map(|i| thread::spawn(move || get_json(addr, &format!("/call/c?tenant=t{i}")).0))
        .collect();
    let full = wait_pool(addr, "c", |p| p["in_flight"] == 4 && p["waiting"] == 2);
    assert_eq!(full["limit"], 4);
    // The 7th call is refused at once with 503 and Retry-After.
    let (s, h, body) = req(addr, "GET", "/call/c?tenant=t9");
    assert_eq!(s, 503, "{body}");
    assert_eq!(header(&h, "retry-after"), Some("1"));
    assert!(body.contains("\"reason\":\"full\""), "{body}");
    // A and B are untouched.
    for dep in ["a", "b"] {
        for i in 0..10 {
            let (s, _) = get_json(addr, &format!("/call/{dep}?tenant=t{i}"));
            assert_eq!(s, 200, "{dep} must not be affected by c");
        }
    }
    assert_eq!(pool(addr, "a")["in_flight"], 0);
    // Release c: every held and queued call completes.
    req(addr, "POST", "/admin/release?dep=c");
    let statuses: Vec<u16> = callers.into_iter().map(|c| c.join().unwrap()).collect();
    assert_eq!(statuses, vec![200; 6]);
    let p = pool(addr, "c");
    assert_eq!(
        (p["in_flight"].as_u64(), p["waiting"].as_u64()),
        (Some(0), Some(0))
    );
    assert_eq!(
        (p["admitted"].as_u64(), p["rejected_full"].as_u64()),
        (Some(6), Some(1))
    );
}

#[test]
fn a_tenant_is_capped_at_its_share_of_the_pool() {
    let r = start(test_config());
    let addr = r.addr();
    req(addr, "POST", "/admin/hold?dep=a");
    // Pool a has 8 permits and the share is 0.5: one tenant may hold 4.
    let callers: Vec<_> = (0..4)
        .map(|_| thread::spawn(move || get_json(addr, "/call/a?tenant=noisy").0))
        .collect();
    wait_pool(addr, "a", |p| p["in_flight"] == 4);
    let (s, h, body) = req(addr, "GET", "/call/a?tenant=noisy");
    assert_eq!(s, 429, "{body}");
    assert_eq!(header(&h, "retry-after"), Some("1"));
    assert!(body.contains("tenant_cap"));
    // Another tenant still gets a permit.
    let quiet = thread::spawn(move || get_json(addr, "/call/a?tenant=quiet").0);
    let p = wait_pool(addr, "a", |p| p["in_flight"] == 5);
    assert_eq!(
        (
            p["tenants_in_flight"].as_u64(),
            p["max_tenant_in_flight"].as_u64()
        ),
        (Some(2), Some(4))
    );
    assert_eq!(p["rejected_tenant_cap"], 1);
    req(addr, "POST", "/admin/release?dep=a");
    for c in callers {
        assert_eq!(c.join().unwrap(), 200);
    }
    assert_eq!(quiet.join().unwrap(), 200);
}

#[test]
fn a_slow_dependency_times_out_and_frees_its_permit() {
    let mut cfg = test_config();
    cfg.call_timeout_ms = 50;
    let r = start(cfg);
    let addr = r.addr();
    let (s, v) = {
        let (s, _, body) = req(addr, "POST", "/admin/latency?dep=b&ms=5000");
        (s, body)
    };
    assert_eq!(s, 200, "{v}");
    let (s, _) = get_json(addr, "/call/b?tenant=t1");
    assert_eq!(s, 504);
    assert_eq!(
        pool(addr, "b")["in_flight"],
        0,
        "the permit is released on timeout"
    );
    req(addr, "POST", "/admin/latency?dep=b&ms=0");
    assert_eq!(get_json(addr, "/call/b?tenant=t1").0, 200);
}

#[test]
fn a_queued_caller_gives_up_after_max_wait() {
    let mut cfg = test_config();
    cfg.max_wait_ms = 30;
    let r = start(cfg);
    let addr = r.addr();
    req(addr, "POST", "/admin/hold?dep=c");
    let held: Vec<_> = (0..4)
        .map(|i| thread::spawn(move || get_json(addr, &format!("/call/c?tenant=h{i}")).0))
        .collect();
    wait_pool(addr, "c", |p| p["in_flight"] == 4);
    let (s, _, body) = req(addr, "GET", "/call/c?tenant=late");
    assert_eq!(s, 503);
    assert!(body.contains("queue_timeout"), "{body}");
    assert_eq!(pool(addr, "c")["waiting"], 0);
    req(addr, "POST", "/admin/release?dep=c");
    for h in held {
        assert_eq!(h.join().unwrap(), 200);
    }
}

#[test]
fn adaptive_gateway_reports_its_limit() {
    let mut cfg = test_config();
    cfg.adaptive = true;
    let r = start(cfg);
    for i in 0..20 {
        assert_eq!(get_json(r.addr(), &format!("/call/a?tenant=t{i}")).0, 200);
    }
    let p = pool(r.addr(), "a");
    assert_eq!(p["kind"], "gradient");
    assert!(p["limit"].as_u64().unwrap() >= 1);
}

#[test]
fn error_statuses() {
    let r = start(test_config());
    let addr = r.addr();
    for (method, target, want) in [
        ("GET", "/call/zzz?tenant=t", 404),
        ("GET", "/call/a", 400),
        ("GET", "/call/a?tenant=no%20spaces", 400),
        ("GET", "/route", 400),
        ("GET", "/nothing", 404),
        ("POST", "/call/a?tenant=t", 405),
        ("GET", "/admin/hold?dep=a", 405),
        ("POST", "/admin/hold?dep=zzz", 400),
        ("POST", "/admin/latency?dep=a&ms=-1", 400),
        ("POST", "/admin/reboot?dep=a", 404),
    ] {
        let (s, _, body) = req(addr, method, target);
        assert_eq!(s, want, "{method} {target}: {body}");
    }
    // Malformed HTTP gets a 400, not a dropped connection.
    use std::io::{Read, Write};
    let mut s = std::net::TcpStream::connect(addr).unwrap();
    s.write_all(b"garbage\r\n\r\n").unwrap();
    let mut out = String::new();
    s.read_to_string(&mut out).unwrap();
    assert!(out.starts_with("HTTP/1.1 400"), "{out}");
}
