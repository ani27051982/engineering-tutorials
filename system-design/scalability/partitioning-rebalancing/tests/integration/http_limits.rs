//! What a client can send, over raw sockets: bodies and heads that are not
//! understood are refused and never stored, keys stay the keys that were
//! sent, connections are limited; and what the admin API refuses.
//!
//! Author: Animesh Kumar Dubey

use crate::support::*;
use partitioning_rebalancing::http::{MAX_CONNECTIONS, MAX_HEAD_BYTES};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::time::{Duration, Instant};

/// Send raw bytes and return everything the server answers.
fn raw(addr: SocketAddr, bytes: &[u8]) -> String {
    let mut s = TcpStream::connect(addr).unwrap();
    s.set_read_timeout(Some(Duration::from_secs(20))).unwrap();
    // The server may answer and stop reading before all of it is sent.
    let _ = s.write_all(bytes);
    let mut out = Vec::new();
    let _ = s.read_to_end(&mut out);
    String::from_utf8(out).unwrap()
}

fn value(addr: SocketAddr, target: &str) -> String {
    let (s, v) = get_json(addr, target);
    assert_eq!(s, 200, "{target}: {v}");
    v["value"].as_str().unwrap().to_string()
}

#[test]
fn a_chunked_body_is_refused_and_never_stored_as_empty() {
    let r = start(test_config());
    let a = r.addr();
    assert_eq!(req(a, "PUT", "/kv/doc", "old").0, 200);
    let out = raw(
        a,
        b"PUT /kv/doc HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nnew\r\n0\r\n\r\n",
    );
    assert!(out.starts_with("HTTP/1.1 411 "), "{out}");
    assert_eq!(value(a, "/kv/doc"), "old");
    // Neither is a body that is cut short.
    let mut s = TcpStream::connect(a).unwrap();
    s.write_all(b"PUT /kv/doc HTTP/1.1\r\nContent-Length: 10\r\n\r\nshort")
        .unwrap();
    s.shutdown(std::net::Shutdown::Write).unwrap();
    let mut out = String::new();
    s.read_to_string(&mut out).unwrap();
    assert!(out.starts_with("HTTP/1.1 400 "), "{out}");
    assert_eq!(value(a, "/kv/doc"), "old");
}

#[test]
fn different_keys_stay_different() {
    let r = start(test_config());
    let a = r.addr();
    for key in ["a", "kv/a", "kv/kv/a", "a/", "a//", "/a", "n1/kv/a"] {
        assert_eq!(req(a, "PUT", &format!("/kv/{key}"), key).0, 200, "{key}");
    }
    for key in ["a", "kv/a", "kv/kv/a", "a/", "a//", "/a", "n1/kv/a"] {
        let (_, v) = get_json(a, &format!("/kv/{key}"));
        assert_eq!(v["value"], key);
        // The node endpoint means the same key by the same text.
        let node = v["node"].as_str().unwrap();
        assert_eq!(value(a, &format!("/node/{node}/kv/{key}")), key);
    }
    // Bytes that are not UTF-8 are refused, not all replaced by one sign.
    assert_eq!(req(a, "PUT", "/kv/%FF", "x").0, 400);
    assert_eq!(req(a, "PUT", "/kv/", "x").0, 400, "empty key");
    // The limit is in bytes: 86 euro signs are 258.
    assert_eq!(
        req(a, "PUT", &format!("/kv/{}", "%E2%82%AC".repeat(86)), "x").0,
        400
    );
    assert_eq!(
        req(a, "PUT", &format!("/kv/{}", "%E2%82%AC".repeat(85)), "x").0,
        200
    );
}

#[test]
fn a_refused_request_is_answered_counted_and_logged() {
    let r = start(test_config());
    let a = r.addr();
    // A header line that never ends is refused at 16 KiB, not collected.
    let mut endless = b"GET /health HTTP/1.1\r\nX-Pad: ".to_vec();
    endless.resize(4 * MAX_HEAD_BYTES, b'x');
    let out = raw(a, &endless);
    assert!(out.starts_with("HTTP/1.1 431 "), "{out}");
    assert!(out.contains("X-Request-Id: req-"), "{out}");
    let big = "PUT /kv/big HTTP/1.1\r\nContent-Length: 1048577\r\n\r\n";
    assert!(raw(a, big.as_bytes()).starts_with("HTTP/1.1 413 "));
    let (_, _, m) = req(a, "GET", "/metrics", "");
    for status in [413, 431] {
        let line = format!("pr_http_requests_total{{endpoint=\"other\",status=\"{status}\"}} 1");
        assert!(m.lines().any(|l| l == line), "missing {line}\n{m}");
    }
    let logs = r.service.recent_logs();
    assert!(logs.iter().any(|l| l.contains("\"status\":431")));
}

#[test]
fn connections_are_limited_and_come_back() {
    let r = start(test_config());
    let a = r.addr();
    let idle: Vec<TcpStream> = (0..MAX_CONNECTIONS)
        .map(|_| TcpStream::connect(a).unwrap())
        .collect();
    let out = raw(a, b"");
    assert!(out.starts_with("HTTP/1.1 503 "), "{out}");
    drop(idle);
    let t0 = Instant::now();
    while !raw(a, b"GET /health HTTP/1.1\r\n\r\n").starts_with("HTTP/1.1 200 ") {
        assert!(t0.elapsed() < Duration::from_secs(20), "no place came back");
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn the_admin_api_refuses_what_it_cannot_do() {
    let r = start(test_config()); // 4 nodes, 2 copies
    let a = r.addr();
    let post = |t: &str| req(a, "POST", t, "").0;
    assert_eq!(
        post("/admin/throttle?bytes_per_s=18446744073709551615"),
        400
    );
    assert_eq!(post("/admin/nodes?id=4294967296"), 400);
    assert_eq!(post("/admin/decommission?node=n4"), 202);
    assert_eq!(post("/admin/decommission?node=n3"), 202);
    let (s, _, b) = req(a, "POST", "/admin/decommission?node=n2", "");
    assert_eq!(s, 409, "one node cannot hold two copies: {b}");
    wait_idle(a);
    for id in 5..=100 {
        assert_eq!(post(&format!("/admin/nodes?id={id}")), 202, "{id}");
    }
    assert_eq!(post("/admin/nodes?id=101"), 409, "at most 100 nodes");
}
