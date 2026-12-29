//! What a client can do to the HTTP layer with raw bytes, slowness and
//! many connections, and what the server answers.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{get, lesson, start};
use multi_region_active_active::geo::Strategy;
use multi_region_active_active::http::{
    send, Handler, Request, Response, Server, REQUEST_DEADLINE,
};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::sync::Arc;
use std::time::Duration;

/// Send raw bytes and read until the server closes: status and body.
fn raw(addr: SocketAddr, bytes: &[u8]) -> (u16, String) {
    let mut s = TcpStream::connect(addr).expect("connect");
    s.set_read_timeout(Some(Duration::from_secs(30))).unwrap();
    // The server may answer and close before everything is written.
    let _ = s.write_all(bytes);
    let mut out = Vec::new();
    let _ = s.read_to_end(&mut out);
    let text = String::from_utf8_lossy(&out).into_owned();
    let status = text
        .split_whitespace()
        .nth(1)
        .and_then(|c| c.parse().ok())
        .unwrap_or(0);
    let body = text.split_once("\r\n\r\n").map_or("", |x| x.1).to_string();
    (status, body)
}

fn echo() -> Handler {
    Arc::new(|r: &Request| {
        assert_ne!(r.path, "/panic", "the handler's own bug");
        Response::json(200, "{}".into())
    })
}

/// Bug: the 16 KiB limit was checked only after a whole line had been read,
/// so one endless line filled the memory.
#[test]
fn an_endless_request_line_or_header_is_refused_while_it_is_read() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    let junk = vec![b'a'; 4 * 1024 * 1024];
    let (s, b) = raw(a, &junk);
    assert_eq!(s, 431, "{b}");
    assert!(b.contains("\"error\""), "{b}");
    let mut head = b"GET /health HTTP/1.1\r\nX-A: ".to_vec();
    head.extend_from_slice(&junk);
    assert_eq!(raw(a, &head).0, 431);
    let many = format!("GET /health HTTP/1.1\r\n{}\r\n", "X-A: b\r\n".repeat(4_000));
    assert_eq!(raw(a, many.as_bytes()).0, 431);
    assert_eq!(get(a, "/health").0, 200);
}

#[test]
fn unclear_or_unsupported_bodies_are_refused() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    for (head, code) in [
        ("Transfer-Encoding: chunked", 411),
        ("Content-Length: -5", 400),
        ("Content-Length: 5\r\nContent-Length: 6", 400),
        ("Content-Length: 18446744073709551616", 413),
        ("Content-Length : 5", 400),
        ("no colon", 400),
    ] {
        let (s, b) = raw(
            a,
            format!("PUT /kv/k HTTP/1.1\r\n{head}\r\n\r\nhello").as_bytes(),
        );
        assert_eq!(s, code, "{head}: {b}");
        assert!(b.contains("\"error\""), "{b}");
    }
    // Nothing of that was stored.
    assert_eq!(get(a, "/kv/k").0, 404);
}

#[test]
fn a_cut_body_stores_nothing() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    let mut s = TcpStream::connect(a).unwrap();
    s.write_all(b"PUT /kv/k HTTP/1.1\r\nContent-Length: 10\r\n\r\nhalf")
        .unwrap();
    s.shutdown(std::net::Shutdown::Write).unwrap();
    let mut out = String::new();
    s.read_to_string(&mut out).unwrap();
    assert!(out.starts_with("HTTP/1.1 400 "), "{out}");
    assert_eq!(get(a, "/kv/k").0, 404);
}

#[test]
fn a_request_that_never_ends_is_given_up() {
    assert_eq!(REQUEST_DEADLINE, Duration::from_secs(10));
    let server = Server::start_with("127.0.0.1:0", echo(), 8, Duration::from_millis(200)).unwrap();
    let (s, b) = raw(server.local_addr(), b"GET / HTTP/1.1\r\nX-A: 1\r\n");
    assert_eq!(s, 408, "{b}");
}

#[test]
fn connections_are_limited_and_come_back() {
    let server = Server::start_with("127.0.0.1:0", echo(), 2, Duration::from_secs(60)).unwrap();
    let a = server.local_addr();
    // Accepted in order, so these two hold both places before the third.
    let held: Vec<TcpStream> = (0..2).map(|_| TcpStream::connect(a).unwrap()).collect();
    let (s, b) = raw(a, b"");
    assert_eq!(s, 503, "{b}");
    drop(held);
    // The places come free as soon as the server notices.
    while send(a, "GET", "/", &[], "").map_or(503, |r| r.0) != 200 {
        std::thread::yield_now();
    }
}

#[test]
fn a_panicking_handler_answers_500_and_the_server_goes_on() {
    let server = Server::start("127.0.0.1:0", echo()).unwrap();
    let a = server.local_addr();
    let (s, _, b) = send(a, "GET", "/panic", &[], "").unwrap();
    assert_eq!((s, b.as_str()), (500, "{\"error\":\"internal error\"}"));
    assert_eq!(send(a, "GET", "/", &[], "").unwrap().0, 200);
}
