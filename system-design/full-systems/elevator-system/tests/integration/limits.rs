//! What a bad client, a long life or an awkward moment does to the service.
//!
//! Author: Animesh Kumar Dubey

use crate::support::*;
use elevator_system::server::{ServiceConfig, MAX_PENDING};
use std::io::{Read, Write};
use std::net::TcpStream;

/// Send raw bytes, return the raw answer.
fn raw(r: &Running, bytes: &[u8]) -> String {
    let mut s = TcpStream::connect(r.addr()).unwrap();
    s.write_all(bytes).unwrap();
    let mut out = String::new();
    s.read_to_string(&mut out).unwrap();
    out
}

fn post(r: &Running, path: &str, body: &str) -> u16 {
    call(r, "POST", path, &[], body).0
}

fn trip(r: &Running, key: &str, body: &str) -> (u16, serde_json::Value) {
    json(
        r,
        "POST",
        "/v1/destination-requests",
        &[("Idempotency-Key", key)],
        body,
    )
}

#[test]
fn requests_that_cannot_be_read_are_answered_counted_and_logged() {
    let r = start();
    for (bytes, status) in [
        (&b"NONSENSE\r\n\r\n"[..], 400),
        (b"GET /health HTTP/1.1\r\nno colon\r\n\r\n", 400),
        (
            b"POST /v1/hall-calls HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n",
            411,
        ),
        (
            b"POST /v1/hall-calls HTTP/1.1\r\nContent-Length: 2000000\r\n\r\n",
            413,
        ),
        (&[b'x'; 20_000], 431),
    ] {
        let a = raw(&r, bytes);
        assert!(a.starts_with(&format!("HTTP/1.1 {status} ")), "{a}");
        assert!(a.contains("X-Request-Id: req-"), "{a}");
    }
    assert_eq!(call(&r, "GET", "/health", &[], "").0, 200);
    let (_, _, m) = call(&r, "GET", "/metrics", &[], "");
    assert!(
        m.contains("elevator_http_requests_total{endpoint=\"other\",status=\"400\"} 2"),
        "{m}"
    );
    let refused = r
        .service
        .recent_logs()
        .iter()
        .filter(|l| l.contains("\"request refused\""))
        .count();
    assert_eq!(refused, 5);
}

#[test]
fn unknown_paths_are_404_and_known_paths_with_a_wrong_method_405() {
    let r = start();
    for (method, path, want) in [
        ("GET", "/v1/nothing", 404),
        ("GET", "/v1", 404),
        ("POST", "/v1/cars/A/nothing", 404),
        ("GET", "//", 404),
        ("POST", "/v1/status", 405),
        ("GET", "/v1/hall-calls", 405),
        ("DELETE", "/v1/destination-requests/dr-000001", 405),
        ("GET", "/v1/admin/fire", 405),
        ("GET", "/v1/destination-requests/dr-1", 404),
        ("GET", "/v1/destination-requests/7", 404),
    ] {
        assert_eq!(call(&r, method, path, &[], "").0, want, "{method} {path}");
    }
}

#[test]
fn the_mass_is_checked_and_belongs_to_the_idempotency_key() {
    let r = start();
    advance(&r, 1.0);
    let body = r#"{"from":0,"to":9,"mass_kg":140}"#;
    assert_eq!(trip(&r, "m1", body).0, 202);
    assert_eq!(trip(&r, "m1", body).0, 200);
    let (s, _) = trip(&r, "m1", r#"{"from":0,"to":9}"#);
    assert_eq!(s, 409, "another mass is another request");
    for mass in ["10", "251", "-75", "\"75\"", "null", "true"] {
        let body = format!("{{\"from\":0,\"to\":9,\"mass_kg\":{mass}}}");
        assert_eq!(trip(&r, "m2", &body).0, 400, "{mass}");
    }
    assert_eq!(status(&r)["requests"], 1);
}

#[test]
fn finished_requests_are_forgotten_after_their_time_and_open_ones_are_not() {
    let r = start_with(ServiceConfig {
        speed: 0.0,
        keep_finished_s: 600.0,
        ..ServiceConfig::default()
    });
    advance(&r, 1.0);
    let first = request(&r, "k1", 0, 9);
    advance(&r, 300.0);
    assert_eq!(request(&r, "k1", 0, 9)["duplicate"], true);
    assert_eq!(r.service.requests(), vec![("dr-000001".into(), true)]);
    advance(&r, 700.0);
    assert!(r.service.requests().is_empty());
    let path = format!("/v1/destination-requests/{}", first["id"].as_str().unwrap());
    assert_eq!(call(&r, "GET", &path, &[], "").0, 404);
    // The key is free again, the number is not used twice, and the totals
    // still count everybody.
    assert_eq!(request(&r, "k1", 0, 12)["id"], "dr-000002");
    let st = status(&r);
    assert_eq!((&st["requests"], &st["delivered"]), (&2.into(), &1.into()));
    // Nobody can be served without a controller: an open request stays.
    for c in ["ctl-a", "ctl-b"] {
        assert_eq!(
            post(&r, &format!("/v1/admin/controllers/{c}/crash"), ""),
            200
        );
    }
    request(&r, "k3", 20, 3);
    advance(&r, 2_000.0);
    assert_eq!(status(&r)["pending"], 1);
    assert_eq!(request(&r, "k3", 20, 3)["duplicate"], true);
}

#[test]
fn only_so_many_people_can_wait_at_once() {
    use elevator_system::http::Request;
    let r = start(); // the clock stands still: nobody is served
    let ask = || {
        r.service
            .handle(&Request {
                method: "POST".into(),
                path: "/v1/destination-requests".into(),
                query: Vec::new(),
                headers: Vec::new(),
                body: br#"{"from":0,"to":9}"#.to_vec(),
            })
            .status
    };
    for k in 0..MAX_PENDING {
        assert_eq!(ask(), 202, "{k}");
    }
    assert_eq!(ask(), 503);
}

#[test]
fn the_wait_of_somebody_let_out_of_a_broken_car_runs_on() {
    let r = start();
    advance(&r, 1.0);
    let car = request(&r, "w1", 0, 30)["car"]
        .as_str()
        .unwrap()
        .to_string();
    advance(&r, 8.0);
    assert_eq!(
        post(&r, &format!("/v1/admin/cars/{car}/breakdown"), ""),
        200
    );
    for c in ["ctl-a", "ctl-b"] {
        assert_eq!(
            post(&r, &format!("/v1/admin/controllers/{c}/crash"), ""),
            200
        );
    }
    advance(&r, 60.0);
    let wait = |r: &Running| {
        let (_, v) = json(r, "GET", "/v1/destination-requests/dr-000001", &[], "");
        assert_eq!(v["status"], "waiting", "{v}");
        v["wait_s"].as_f64().unwrap()
    };
    let before = wait(&r);
    advance(&r, 100.0);
    assert!((wait(&r) - before - 100.0).abs() < 0.2);
}

#[test]
fn a_fire_alarm_is_accepted_while_the_power_is_out_and_the_other_way_round() {
    let r = start();
    advance(&r, 1.0);
    request(&r, "fp", 0, 30);
    advance(&r, 9.0);
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":false}"#), 200);
    assert_eq!(post(&r, "/v1/admin/fire", r#"{"floor":12}"#), 200);
    assert_eq!(
        post(&r, "/v1/admin/fire", r#"{"floor":13}"#),
        409,
        "one recall at a time"
    );
    assert_eq!(status(&r)["mode"], "fire");
    advance(&r, 120.0);
    let (_, v) = json(&r, "GET", "/v1/destination-requests/dr-000001", &[], "");
    assert_eq!(v["status"], "evacuated");
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":true}"#), 200);
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":false}"#), 200);
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":false}"#), 409);
    assert_eq!(post(&r, "/v1/admin/fire/reset", ""), 200);
    assert_eq!(
        post(&r, "/v1/admin/fire", r#"{"floor":3}"#),
        200,
        "the alarm may go off again during the reset"
    );
    assert_eq!(post(&r, "/v1/admin/fire/reset", ""), 200);
    advance(&r, 120.0);
    assert_eq!(status(&r)["mode"], "power", "the mains are still out");
    assert_eq!(post(&r, "/v1/admin/power", r#"{"on":true}"#), 200);
    advance(&r, 60.0);
    let st = status(&r);
    assert_eq!((&st["mode"], &st["pending"]), (&"normal".into(), &0.into()));
    assert_eq!(st["invariant_violations"], 0);
}

#[test]
fn a_car_is_not_repaired_and_takes_no_calls_during_a_fire() {
    let r = start();
    advance(&r, 1.0);
    assert_eq!(post(&r, "/v1/admin/cars/C/breakdown", ""), 200);
    advance(&r, 30.0);
    assert_eq!(post(&r, "/v1/admin/fire", r#"{"floor":12}"#), 200);
    assert_eq!(post(&r, "/v1/admin/cars/C/repair", ""), 409);
    assert_eq!(post(&r, "/v1/cars/C/car-calls", r#"{"floor":12}"#), 409);
    assert_eq!(post(&r, "/v1/admin/fire/reset", ""), 200);
    advance(&r, 30.0);
    assert_eq!(post(&r, "/v1/admin/cars/C/repair", ""), 200);
}

#[test]
fn a_broken_safety_rule_is_logged_not_only_counted() {
    let mut cfg = ServiceConfig {
        speed: 0.0,
        ..ServiceConfig::default()
    };
    cfg.sim.sensor_check = false; // the bug of worked example 4
    let r = start_with(cfg);
    advance(&r, 1.0);
    let car = request(&r, "v1", 0, 30)["car"]
        .as_str()
        .unwrap()
        .to_string();
    for (mm, want) in [("11", 400), ("nan", 400), ("x", 400), ("10", 200)] {
        let path = format!("/v1/admin/cars/{car}/sensor-fault?drift_mm_per_m={mm}");
        assert_eq!(post(&r, &path, ""), want, "{mm}");
    }
    advance(&r, 120.0);
    assert_ne!(status(&r)["invariant_violations"], 0);
    let lines = r.service.recent_logs();
    let alarms: Vec<_> = lines
        .iter()
        .filter(|l| l.contains("safety invariant violated"))
        .collect();
    assert_eq!(alarms.len(), 8, "the first eight, then only the counter");
    assert!(alarms[0].contains("\"error\"") && alarms[0].contains("doors open away"));
}
