//! What a careless or hostile client can send over a raw socket: every case
//! ends in a clean answer or a closed connection, and the server goes on.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{quiet, start};
use cap_consistency_levels::http::{send, Handler, Request, Response, Server};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

/// Send bytes, keep the connection open, and return the status answered
/// (0 if the server closed without an answer).
fn raw(addr: SocketAddr, bytes: &[u8]) -> u16 {
    let mut s = TcpStream::connect(addr).unwrap();
    // The server may answer and close before it has read everything.
    let _ = s.write_all(bytes);
    status(&mut s)
}

fn status(s: &mut TcpStream) -> u16 {
    let mut head = Vec::new();
    let _ = s.read_to_end(&mut head);
    let text = String::from_utf8_lossy(&head);
    text.split(' ').nth(1).map_or(0, |c| c.parse().unwrap())
}

#[test]
fn broken_requests_get_a_clean_answer_and_the_server_goes_on() {
    let r = start(quiet());
    let a = r.addr();
    let long = "x".repeat(64 * 1024);
    for (request, code) in [
        (long.clone(), 431),
        (format!("GET /health HTTP/1.1\r\nX-Long: {long}"), 431),
        ("GET /health HTTP/1.1\r\nno colon\r\n\r\n".into(), 400),
        ("GET /health HTTP/1.1\r\nHost : x\r\n\r\n".into(), 400),
        (
            "PUT /kv/k HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n1\r\nv\r\n0\r\n\r\n".into(),
            411,
        ),
        (
            "PUT /kv/k HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nvv".into(),
            400,
        ),
        (
            "PUT /kv/k HTTP/1.1\r\nContent-Length: -1\r\n\r\nv".into(),
            400,
        ),
        (
            "PUT /kv/k HTTP/1.1\r\nContent-Length: 9999999\r\n\r\nv".into(),
            413,
        ),
    ] {
        let shown = &request[..request.len().min(60)];
        assert_eq!(raw(a, request.as_bytes()), code, "{shown}");
        assert_eq!(send(a, "GET", "/health", &[], "").unwrap().0, 200);
    }
    assert_eq!(send(a, "GET", "/kv/k", &[], "").unwrap().0, 404);
}

#[test]
fn a_body_that_is_cut_short_is_not_written() {
    let r = start(quiet());
    let a = r.addr();
    let mut s = TcpStream::connect(a).unwrap();
    s.write_all(b"PUT /kv/k HTTP/1.1\r\nContent-Length: 10\r\n\r\nhalf")
        .unwrap();
    s.shutdown(std::net::Shutdown::Write).unwrap();
    assert_eq!(status(&mut s), 400);
    assert_eq!(send(a, "GET", "/kv/k", &[], "").unwrap().0, 404);
}

fn echo() -> Handler {
    Arc::new(|r: &Request| {
        assert_ne!(r.path, "/panic", "a bug in the handler");
        Response::json(200, "{}".into())
    })
}

#[test]
fn a_slow_client_cannot_hold_a_thread_by_sending_now_and_then() {
    let within = Duration::from_millis(200);
    let server = Server::start_with("127.0.0.1:0", echo(), 16, within).unwrap();
    let mut s = TcpStream::connect(server.local_addr()).unwrap();
    let mut slow = s.try_clone().unwrap();
    slow.write_all(b"GET / HTTP/1.1\r\nX-Slow: ").unwrap();
    // One more byte again and again, until the server hangs up.
    let writer = thread::spawn(move || {
        while slow.write_all(b"x").is_ok() {
            thread::sleep(Duration::from_millis(5));
        }
    });
    assert_eq!(status(&mut s), 408);
    writer.join().unwrap();
}

#[test]
fn open_connections_are_limited_and_come_free_again() {
    let within = Duration::from_secs(10);
    let server = Server::start_with("127.0.0.1:0", echo(), 2, within).unwrap();
    let a = server.local_addr();
    let idle: Vec<TcpStream> = (0..2).map(|_| TcpStream::connect(a).unwrap()).collect();
    let mut third = TcpStream::connect(a).unwrap();
    assert_eq!(status(&mut third), 503);
    drop(idle);
    // The two threads notice the closed sockets: from then on it answers.
    while !matches!(send(a, "GET", "/", &[], ""), Ok((200, _, _))) {
        thread::yield_now();
    }
}

#[test]
fn a_panic_in_the_handler_is_answered_with_500() {
    let server = Server::start("127.0.0.1:0", echo()).unwrap();
    let a = server.local_addr();
    assert_eq!(send(a, "GET", "/panic", &[], "").unwrap().0, 500);
    assert_eq!(send(a, "GET", "/", &[], "").unwrap().0, 200);
}
