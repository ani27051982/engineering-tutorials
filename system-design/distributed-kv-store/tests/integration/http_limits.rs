//! What one client can do to the server, byte by byte over raw sockets.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{call, start};
use kvstore::cluster::Config;
use kvstore::http::{send, Handler, Limits, Request, Response, Server, MAX_BODY_BYTES};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::sync::Arc;
use std::time::Duration;

/// Send `raw` and return everything the server answers.
fn raw(addr: SocketAddr, raw: &[u8]) -> String {
    let mut s = TcpStream::connect(addr).unwrap();
    s.write_all(raw).expect("the server reads or drains it");
    answer(&mut s)
}

fn answer(s: &mut TcpStream) -> String {
    s.set_read_timeout(Some(Duration::from_secs(30))).unwrap();
    let mut out = String::new();
    s.read_to_string(&mut out).expect("a whole answer");
    out
}

fn small_server(limits: Limits) -> Server {
    let handler: Handler = Arc::new(|r: &Request| match r.path.as_str() {
        "/panic" => panic!("a bug in the handler"),
        "/big" => Response::json(200, "x".repeat(32 * 1024 * 1024)),
        _ => Response::json(200, "{}".into()),
    });
    Server::start_with("127.0.0.1:0", handler, limits).unwrap()
}

/// Ask until the server has room again. Fails after 30 s.
fn wait_until_served(addr: SocketAddr) {
    for _ in 0..3_000 {
        if matches!(send(addr, "GET", "/", &[], ""), Ok((200, _, _))) {
            return;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    panic!("no room within 30 s");
}

/// A line that never ends is cut off at the head limit, and the client gets
/// to read why, although it has sent far more.
#[test]
fn endless_request_line_gets_431() {
    let s = start(Config::default());
    let out = raw(s.addr(), &vec![b'a'; 1024 * 1024]);
    assert!(out.starts_with("HTTP/1.1 431 "), "{out}");
}

/// A body over the limit gets its answer, not a connection reset.
#[test]
fn oversized_body_gets_413() {
    let s = start(Config::default());
    let n = 3 * MAX_BODY_BYTES;
    let mut req = format!("PUT /kv/k HTTP/1.1\r\nContent-Length: {n}\r\n\r\n").into_bytes();
    req.resize(req.len() + n, b'x');
    let out = raw(s.addr(), &req);
    assert!(out.starts_with("HTTP/1.1 413 "), "{out}");
    assert_eq!(call(s.addr(), "GET", "/kv/k", None, "").0, 404);
}

/// Requests whose body cannot be understood must not change the value.
#[test]
fn unreadable_values_are_refused_and_change_nothing() {
    let s = start(Config::default());
    let addr = s.addr();
    call(addr, "PUT", "/kv/k", None, "kept");
    let requests: [(&[u8], &str); 5] = [
        (
            b"PUT /kv/k HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n",
            "411",
        ),
        (
            b"PUT /kv/k HTTP/1.1\r\nContent-Length: 2\r\n\r\n\xFF\xFE",
            "400",
        ),
        (b"PUT /kv/%FF HTTP/1.1\r\nContent-Length: 1\r\n\r\nx", "400"),
        (
            b"PUT /kv/k HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 5\r\n\r\nhello",
            "400",
        ),
        (
            b"PUT /kv/k HTTP/1.1\r\nContent-Length : 5\r\n\r\nhello",
            "400",
        ),
    ];
    for (req, status) in requests {
        let out = raw(addr, req);
        assert!(out.starts_with(&format!("HTTP/1.1 {status} ")), "{out}");
    }
    let body = call(addr, "GET", "/kv/k", None, "").2;
    assert_eq!(body["values"], serde_json::json!(["kept"]));
}

/// One byte at a time is not a way to keep a thread: the whole request has
/// one deadline.
#[test]
fn a_dripping_request_gets_408() {
    let server = small_server(Limits {
        request: Duration::from_millis(200),
        ..Limits::default()
    });
    let mut s = TcpStream::connect(server.local_addr()).unwrap();
    let mut drip = s.try_clone().unwrap();
    let writer = std::thread::spawn(move || {
        for _ in 0..3_000 {
            if drip.write_all(b"a").is_err() {
                return;
            }
            std::thread::sleep(Duration::from_millis(10));
        }
    });
    let out = answer(&mut s);
    assert!(out.starts_with("HTTP/1.1 408 "), "{out}");
    drop(s);
    writer.join().unwrap();
}

/// A client that asks for much and never reads frees its thread, too.
#[test]
fn a_client_that_never_reads_is_dropped() {
    let server = small_server(Limits {
        connections: 1,
        answer: Duration::from_millis(200),
        ..Limits::default()
    });
    let mut s = TcpStream::connect(server.local_addr()).unwrap();
    s.write_all(b"GET /big HTTP/1.1\r\n\r\n").unwrap();
    wait_until_served(server.local_addr());
    drop(s);
}

#[test]
fn connections_over_the_limit_get_503_until_others_close() {
    let server = small_server(Limits {
        connections: 2,
        ..Limits::default()
    });
    let addr = server.local_addr();
    // Accepted in order, so both hold a slot before the third comes.
    let idle = [0, 1].map(|_| TcpStream::connect(addr).unwrap());
    let out = answer(&mut TcpStream::connect(addr).unwrap());
    assert!(out.starts_with("HTTP/1.1 503 "), "{out}");
    assert!(out.contains("Retry-After: 1\r\n"));
    drop(idle);
    wait_until_served(addr);
}

#[test]
fn a_panicking_handler_answers_500_and_frees_its_slot() {
    let server = small_server(Limits {
        connections: 1,
        ..Limits::default()
    });
    let addr = server.local_addr();
    for _ in 0..3 {
        wait_until_served(addr);
        let mut last = 503;
        while last == 503 {
            last = send(addr, "GET", "/panic", &[], "").unwrap().0;
        }
        assert_eq!(last, 500);
    }
}
