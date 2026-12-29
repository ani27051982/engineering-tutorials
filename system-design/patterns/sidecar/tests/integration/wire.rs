//! A sidecar between a raw client and a raw server: bodies and headers must
//! pass unchanged, a broken answer must count as broken, and a path must not
//! mean one thing to the policy and another to the app.
//!
//! Author: Animesh Kumar Dubey

use sidecar::config::{encode, Cluster, Snapshot};
use sidecar::http::Server;
use sidecar::identity::{spiffe, AuthzPolicy, IDENTITY_HEADER, PEER_HEADER};
use sidecar::mesh::demo_keys;
use sidecar::proxy::{Sidecar, SidecarConfig};
use std::io::{Read, Write};
use std::net::{Shutdown, SocketAddr, TcpListener, TcpStream};
use std::sync::{Arc, Mutex};
use std::thread;

type Seen = Arc<Mutex<Vec<Vec<u8>>>>;

/// A server that keeps every request as it came and gives all the same answer.
fn raw_server(answer: &'static [u8]) -> (SocketAddr, Seen) {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = l.local_addr().unwrap();
    let seen = Seen::default();
    let keep = seen.clone();
    thread::spawn(move || {
        for s in l.incoming() {
            let mut s = s.unwrap();
            let mut req = Vec::new();
            let mut buf = [0u8; 4096];
            while !whole(&req) {
                match s.read(&mut buf) {
                    Ok(n) if n > 0 => req.extend_from_slice(&buf[..n]),
                    _ => break,
                }
            }
            keep.lock().unwrap().push(req);
            let _ = s.write_all(answer);
        }
    });
    (addr, seen)
}

fn whole(req: &[u8]) -> bool {
    let Some(end) = req.windows(4).position(|w| w == b"\r\n\r\n") else {
        return false;
    };
    let head = String::from_utf8_lossy(&req[..end]).to_ascii_lowercase();
    let len = head
        .split("content-length: ")
        .nth(1)
        .and_then(|r| r.split("\r\n").next()?.parse::<usize>().ok());
    req.len() >= end + 4 + len.unwrap_or(0)
}

/// Send bytes, read the whole answer.
fn raw(addr: SocketAddr, req: &[u8]) -> Vec<u8> {
    let mut s = TcpStream::connect(addr).unwrap();
    s.write_all(req).unwrap();
    s.shutdown(Shutdown::Write).unwrap();
    let mut out = Vec::new();
    s.read_to_end(&mut out).unwrap();
    out
}

fn status(answer: &[u8]) -> String {
    String::from_utf8_lossy(&answer[9.min(answer.len())..12.min(answer.len())]).into_owned()
}

fn contains(hay: &[u8], needle: &[u8]) -> bool {
    hay.windows(needle.len()).any(|w| w == needle)
}

/// A sidecar in front of `app`, with one cluster `x` for `/x/`.
fn sidecar(app: SocketAddr, upstreams: &[SocketAddr]) -> (Arc<Sidecar>, Server) {
    let mut cfg = SidecarConfig::new("pod-0", &spiffe("shop", "inventory"), demo_keys());
    cfg.app = Some(app);
    cfg.authz = AuthzPolicy::allow("/inventory/", &["*"])
        .and("/inventory/admin/", &[&spiffe("ops", "admin")]);
    let sc = Arc::new(Sidecar::new(cfg));
    let eps: Vec<String> = upstreams.iter().map(SocketAddr::to_string).collect();
    let refs: Vec<&str> = eps.iter().map(String::as_str).collect();
    let snap = Snapshot::new(1).with("/x/", Cluster::new("x", &refs));
    sc.apply_config(&encode(&snap));
    let server = Server::start("127.0.0.1:0", sc.clone().handler()).unwrap();
    (sc, server)
}

const BINARY: &[u8] = b"\xff\xfe\x00\x80 not text";
const ANSWER: &[u8] = b"HTTP/1.1 201 Created\r\nContent-Type: image/png\r\nLocation: /x/9\r\nSet-Cookie: a=1\r\nSet-Cookie: b=2\r\nRetry-After: 3\r\nx-mesh-flags: forged\r\nContent-Length: 13\r\n\r\n\xff\xfe\x00\x80 not text";

fn request(target: &str, token: &str) -> Vec<u8> {
    let mut r = format!(
        "POST {target} HTTP/1.1\r\nHost: a\r\n{token}Content-Type: image/png\r\nAuthorization: Bearer t\r\nIdempotency-Key: k9\r\nAccept: image/*\r\nContent-Length: {}\r\n\r\n",
        BINARY.len()
    )
    .into_bytes();
    r.extend_from_slice(BINARY);
    r
}

fn token() -> String {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as u64;
    let t = demo_keys().mint(&spiffe("shop", "orders"), now, 60_000);
    format!("{IDENTITY_HEADER}: {t}\r\n")
}

#[test]
fn bodies_and_headers_pass_unchanged_in_both_directions() {
    let (app, app_saw) = raw_server(ANSWER);
    let (upstream, upstream_saw) = raw_server(ANSWER);
    let (_sc, server) = sidecar(app, &[upstream]);
    for (target, tok, seen) in [
        ("/outbound/x/1", String::new(), upstream_saw),
        ("/inventory/1", token(), app_saw),
    ] {
        let answer = raw(server.local_addr(), &request(target, &tok));
        assert_eq!(status(&answer), "201", "{target}");
        assert!(answer.ends_with(BINARY), "{target}: answer body changed");
        let head = String::from_utf8_lossy(&answer).to_ascii_lowercase();
        for h in [
            "content-type: image/png",
            "location: /x/9",
            "set-cookie: a=1",
            "set-cookie: b=2",
            "retry-after: 3",
        ] {
            assert_eq!(head.matches(h).count(), 1, "{target}: {h} in\n{head}");
        }
        assert!(
            !head.contains("forged"),
            "x-mesh- headers are the sidecar's"
        );
        let got = seen.lock().unwrap().pop().unwrap();
        assert!(got.ends_with(BINARY), "{target}: request body changed");
        for h in [
            &b"authorization: Bearer t\r\n"[..],
            b"idempotency-key: k9\r\n",
            b"accept: image/*\r\n",
        ] {
            assert!(contains(&got, h), "{target}: a header is lost");
        }
    }
}

#[test]
fn half_an_answer_is_a_failure_and_is_retried_elsewhere() {
    let (dying, _) = raw_server(b"HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n{\"half\":");
    let (good, _) = raw_server(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}");
    let (_sc, server) = sidecar(dying, &[dying, good]);
    let mut retried = 0;
    for _ in 0..2 {
        let answer = raw(server.local_addr(), b"GET /outbound/x/1 HTTP/1.1\r\n\r\n");
        assert_eq!(status(&answer), "200");
        assert!(
            answer.ends_with(b"\r\n\r\n{}"),
            "half a body passed on as whole"
        );
        retried += contains(&answer, b"x-mesh-attempts: 2") as u32;
    }
    assert!(retried >= 1, "round robin reached the dying one");
    // The app behind this sidecar dies the same way: 502, not a short 200.
    let get = format!("GET /inventory/1 HTTP/1.1\r\n{}\r\n", token());
    assert_eq!(status(&raw(server.local_addr(), get.as_bytes())), "502");
}

#[test]
fn chunked_bodies_are_refused_not_lost() {
    let (app, seen) = raw_server(ANSWER);
    let (chunked, _) =
        raw_server(b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nhi\r\n0\r\n\r\n");
    let (_sc, server) = sidecar(app, &[chunked]);
    let post = format!(
        "POST /inventory/1 HTTP/1.1\r\n{}Transfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n",
        token()
    );
    assert_eq!(status(&raw(server.local_addr(), post.as_bytes())), "411");
    assert!(seen.lock().unwrap().is_empty(), "the app never saw it");
    let post = b"POST /outbound/x/1 HTTP/1.1\r\n\r\n";
    assert_eq!(status(&raw(server.local_addr(), post)), "502");
}

#[test]
fn a_path_that_could_mean_another_one_never_reaches_the_app() {
    let (app, seen) = raw_server(ANSWER);
    let (upstream, split) = raw_server(ANSWER);
    let (_sc, server) = sidecar(app, &[upstream]);
    let get = |target: &str| {
        let r = format!("GET {target} HTTP/1.1\r\n{}\r\n", token());
        status(&raw(server.local_addr(), r.as_bytes()))
    };
    assert_eq!(get("/inventory/admin/reindex"), "403");
    assert_eq!(get("/inventory/%61dmin/reindex"), "403");
    for target in [
        "/inventory/items/../admin/reindex",
        "/inventory/%2e/admin/reindex",
        "/inventory/items/%2E%2e/admin/reindex",
        "/inventory/items%2f..%2fadmin/reindex",
        "/inventory//admin/reindex",
        "/inventory/items\\..\\admin/reindex",
        "/inventory/a%0d%0ab",
        "inventory/1",
        "http://a/inventory/1",
        "/%6futbound/x/1",
        "/%6futbound/x/1%20HTTP/1.1%0d%0aX-Injected:%20yes%0d%0a%0d%0a",
        "/%61dmin/drain",
    ] {
        assert_eq!(get(target), "400", "{target}");
    }
    assert!(seen.lock().unwrap().is_empty() && split.lock().unwrap().is_empty());
    assert_eq!(get("/inventory/items/a..b/"), "201", "dots inside a name");
}

#[test]
fn a_lone_carriage_return_cannot_smuggle_a_peer_header() {
    let (app, seen) = raw_server(ANSWER);
    let (_sc, server) = sidecar(app, &[]);
    let r = format!(
        "GET /inventory/1 HTTP/1.1\r\n{}X-A: 1\r{PEER_HEADER}: {}\r\n\r\n",
        token(),
        spiffe("ops", "admin")
    );
    assert_eq!(status(&raw(server.local_addr(), r.as_bytes())), "400");
    assert!(seen.lock().unwrap().is_empty());
}

#[test]
fn a_config_with_impossible_numbers_is_nacked_and_calls_keep_working() {
    let (app, _) = raw_server(ANSWER);
    let (failing, _) = raw_server(b"HTTP/1.1 503 Busy\r\nContent-Length: 0\r\n\r\n");
    let (sc, server) = sidecar(app, &[failing]);
    for opt in ["backoff_ms", "ejection_ms", "timeout_ms"] {
        let text = format!(
            "version 2\ncluster x {opt}=18446744073709551615\nendpoint x {failing}\nroute /x/ x\n"
        );
        let post = format!(
            "POST /admin/config HTTP/1.1\r\nContent-Length: {}\r\n\r\n{text}",
            text.len()
        );
        assert_eq!(status(&raw(server.local_addr(), post.as_bytes())), "400");
        assert_eq!(sc.version(), 1);
        let answer = raw(server.local_addr(), b"GET /outbound/x/1 HTTP/1.1\r\n\r\n");
        assert_eq!(
            status(&answer),
            "503",
            "an answer, not a dropped connection"
        );
    }
}
