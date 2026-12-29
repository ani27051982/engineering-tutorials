//! Clients that break the rules, over raw sockets: what one of them can
//! take from the gateway is bounded, it gets an answer that says what was
//! wrong, and the others are still served.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{get_json, start, test_config};
use bulkhead::http::{send, Handler, Limits, Request, Response, Server};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::sync::Arc;
use std::time::Duration;

/// Send `raw`, keep the sending side open, and read the whole answer.
fn raw(addr: SocketAddr, raw: &[u8]) -> String {
    let mut s = TcpStream::connect(addr).unwrap();
    s.write_all(raw).unwrap();
    let mut out = String::new();
    s.read_to_string(&mut out).unwrap();
    out
}

fn ok_server(limits: Limits) -> Server {
    let handler: Handler = Arc::new(|r: &Request| {
        assert_ne!(r.path, "/panic", "the panic this test asks for");
        Response::json(200, "{}".into())
    });
    Server::start_with("127.0.0.1:0", handler, limits).unwrap()
}

/// Bug: the 16 KB limit on the head was checked after a whole line had been
/// read, so a line without an end was buffered without any limit.
#[test]
fn a_request_line_without_an_end_is_refused_at_the_limit() {
    let r = start(test_config());
    let mut endless = b"GET /".to_vec();
    endless.resize(256 * 1024, b'a');
    let out = raw(r.addr(), &endless);
    assert!(out.starts_with("HTTP/1.1 431 "), "{out}");
    let many = format!(
        "GET / HTTP/1.1\r\n{}",
        "X-Filler: abcdefgh\r\n".repeat(2_000)
    );
    let out = raw(r.addr(), many.as_bytes());
    assert!(out.starts_with("HTTP/1.1 431 "), "{out}");
    assert_eq!(get_json(r.addr(), "/health").0, 200);
}

/// Bug: a body length the parser did not understand, or was told twice, was
/// taken for no body or for the first of the two.
#[test]
fn a_request_whose_body_length_is_unclear_is_refused() {
    let r = start(test_config());
    for (headers, want) in [
        ("Transfer-Encoding: chunked\r\n", 411),
        ("Content-Length: 1\r\nContent-Length: 2\r\n", 400),
        ("Content-Length : 2\r\n", 400),
        ("Content-Length: +2\r\n", 400),
        ("Content-Length: 99999999999999999999999\r\n", 413),
    ] {
        let req = format!("GET /health HTTP/1.1\r\n{headers}\r\nab");
        let out = raw(r.addr(), req.as_bytes());
        assert!(
            out.starts_with(&format!("HTTP/1.1 {want} ")),
            "{headers:?}: {out}"
        );
    }
    assert_eq!(get_json(r.addr(), "/health").0, 200);
}

/// Bug: the refusal of a body over 1 MB was lost, because the connection
/// was closed with the body unread and the kernel sent a reset.
#[test]
fn the_answer_to_a_body_over_the_limit_arrives() {
    let r = start(test_config());
    let mut req = b"POST /call/a HTTP/1.1\r\nContent-Length: 2000000\r\n\r\n".to_vec();
    req.resize(req.len() + 2_000_000, b'x');
    let out = raw(r.addr(), &req);
    assert!(out.starts_with("HTTP/1.1 413 "), "{out}");
    assert!(out.ends_with("{\"error\":\"body too large\"}"), "{out}");
    // Most clients read only after they have sent everything. So the server
    // goes on reading for a while after its answer, or their send would fail.
    let (first, rest) = req.split_at(1_000);
    let mut s = TcpStream::connect(r.addr()).unwrap();
    s.write_all(first).unwrap();
    let mut out = String::new();
    s.read_to_string(&mut out).unwrap();
    assert!(out.starts_with("HTTP/1.1 413 "), "{out}");
    s.write_all(rest).unwrap();
}

/// Bug: the read timeout was per read, so one byte now and then kept a
/// thread for hours.
#[test]
fn a_dripping_client_runs_out_of_time() {
    let server = ok_server(Limits {
        request_time: Duration::from_millis(200),
        ..Limits::default()
    });
    let mut s = TcpStream::connect(server.local_addr()).unwrap();
    s.set_read_timeout(Some(Duration::from_millis(20))).unwrap();
    s.write_all(b"GET / HTTP/1.1\r\n").unwrap();
    let mut answer = Vec::new();
    let mut buf = [0; 1024];
    // A byte of a header every 20 ms, until the server has had enough.
    for _ in 0..1_000 {
        let _ = s.write_all(b"X");
        match s.read(&mut buf) {
            Ok(n) => {
                answer.extend_from_slice(&buf[..n]);
                break;
            }
            Err(e) if matches!(e.kind(), std::io::ErrorKind::WouldBlock) => {}
            Err(e) => panic!("{e}"),
        }
    }
    let answer = String::from_utf8_lossy(&answer);
    assert!(answer.starts_with("HTTP/1.1 408 "), "{answer}");
}

/// Bug: one thread per connection with no bound, so idle connections alone
/// took every thread the system would give.
#[test]
fn connections_over_the_limit_are_refused_and_places_come_back() {
    let server = ok_server(Limits {
        max_connections: 4,
        request_time: Duration::from_secs(60),
    });
    let addr = server.local_addr();
    // Connections are accepted in the order they were made.
    let idle: Vec<_> = (0..4).map(|_| TcpStream::connect(addr).unwrap()).collect();
    let mut fifth = TcpStream::connect(addr).unwrap();
    let mut out = String::new();
    fifth.read_to_string(&mut out).unwrap();
    assert!(out.starts_with("HTTP/1.1 503 "), "{out}");
    assert!(out.contains("Retry-After: 1\r\n") && out.contains("too many connections"));
    drop(idle);
    for _ in 0..2_000 {
        if matches!(send(addr, "GET", "/", &[], ""), Ok((200, _, _))) {
            return;
        }
        std::thread::sleep(Duration::from_millis(5));
    }
    panic!("the places of closed connections never came back");
}

/// Bug: a panic in the handler closed the connection without an answer.
#[test]
fn a_panicking_handler_answers_500_and_the_server_goes_on() {
    let server = ok_server(Limits::default());
    let addr = server.local_addr();
    let (status, _, body) = send(addr, "GET", "/panic", &[], "").unwrap();
    assert_eq!(
        (status, body.as_str()),
        (500, "{\"error\":\"internal error\"}")
    );
    assert_eq!(send(addr, "GET", "/", &[], "").unwrap().0, 200);
}
