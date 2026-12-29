//! What one client can take from the HTTP server, over raw sockets.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{req, start, test_config};
use multi_level_cache::http::{
    send, Handler, Limits, Request, Response, Server, MAX_BODY_BYTES, MAX_HEAD_BYTES,
};
use std::io::{ErrorKind, Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::sync::Arc;
use std::time::Duration;

fn connect(addr: SocketAddr) -> TcpStream {
    let s = TcpStream::connect(addr).unwrap();
    s.set_read_timeout(Some(Duration::from_secs(60))).unwrap();
    s
}

/// Everything the server still sends, until it closes.
fn answer(mut s: TcpStream) -> String {
    let mut out = String::new();
    s.read_to_string(&mut out).unwrap();
    out
}

fn echo_path() -> Handler {
    Arc::new(|r: &Request| Response::json(200, format!("\"{}\"", r.path)))
}

/// A line that never ends is refused once the head limit is reached. The
/// client keeps the connection open and sends no line end, so a server that
/// checks the size only after the whole line would go on reading.
#[test]
fn an_endless_line_is_refused_at_the_head_limit() {
    let r = start(test_config());
    for first in ["", "GET /health HTTP/1.1\r\nX-Long: "] {
        let mut s = connect(r.addr());
        let mut head = first.as_bytes().to_vec();
        head.resize(MAX_HEAD_BYTES, b'a');
        s.write_all(&head).unwrap();
        let got = answer(s);
        assert!(got.starts_with("HTTP/1.1 431 "), "{got}");
    }
    // Many short lines meet the same limit.
    let mut s = connect(r.addr());
    let mut head = b"GET /health HTTP/1.1\r\n".to_vec();
    while head.len() < MAX_HEAD_BYTES {
        head.extend_from_slice(b"A: b\r\n");
    }
    s.write_all(&head).unwrap();
    assert!(answer(s).starts_with("HTTP/1.1 431 "));
    assert_eq!(req(r.addr(), "GET", "/health").0, 200);
}

/// A body over the limit is refused without being kept, and the client can
/// still read the answer although it sent all of it.
#[test]
fn a_body_over_the_limit_gets_its_answer() {
    let r = start(test_config());
    let body = "x".repeat(MAX_BODY_BYTES + 1);
    let (status, _, text) = send(r.addr(), "PUT", "/items/1", &[], &body).unwrap();
    assert_eq!(status, 413, "{text}");
    assert_eq!(r.svc.fleet().db().writes(), 0);
}

/// A slow upload is not cut off either: the client has the time of a whole
/// request to send what the server will not keep. (The pause is the client's
/// own slowness; the server allows ten seconds.)
#[test]
fn a_slow_body_over_the_limit_gets_its_answer() {
    let r = start(test_config());
    let mut s = connect(r.addr());
    let half = vec![b'x'; MAX_BODY_BYTES];
    let head = format!(
        "PUT /items/1 HTTP/1.1\r\nContent-Length: {}\r\n\r\n",
        2 * half.len()
    );
    s.write_all(head.as_bytes()).unwrap();
    s.write_all(&half).unwrap();
    std::thread::sleep(Duration::from_millis(1_500));
    s.write_all(&half).expect("the server still takes the rest");
    let got = answer(s);
    assert!(got.starts_with("HTTP/1.1 413 "), "{got}");
}

/// A client that always sends one more byte before a plain read timeout
/// would keep its thread for ever; the deadline is for the whole request.
#[test]
fn a_request_that_drips_in_meets_one_deadline() {
    let limits = Limits {
        deadline: Duration::from_millis(300),
        ..Limits::default()
    };
    let server = Server::start_with("127.0.0.1:0", echo_path(), limits).unwrap();
    let mut s = connect(server.local_addr());
    s.set_read_timeout(Some(Duration::from_millis(50))).unwrap();
    s.write_all(b"GET /health HTTP/1.1\r\nX-Slow: ").unwrap();
    let mut got = Vec::new();
    let mut buf = [0; 1024];
    // One byte about every 50 ms; far more of them than the deadline allows.
    for _ in 0..200 {
        match s.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => got.extend_from_slice(&buf[..n]),
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
                let _ = s.write_all(b"a");
            }
            Err(e) => panic!("{e}"),
        }
    }
    let got = String::from_utf8(got).unwrap();
    assert!(got.starts_with("HTTP/1.1 408 "), "{got:?}");
}

/// Idle connections over the limit are turned away at once, and their
/// places are free again when they leave.
#[test]
fn connections_over_the_limit_get_503_until_others_leave() {
    let limits = Limits {
        connections: 2,
        deadline: Duration::from_secs(60),
    };
    let server = Server::start_with("127.0.0.1:0", echo_path(), limits).unwrap();
    let addr = server.local_addr();
    // Connections are accepted in the order they were made.
    let idle = [connect(addr), connect(addr)];
    let got = answer(connect(addr));
    assert!(got.starts_with("HTTP/1.1 503 "), "{got:?}");
    drop(idle);
    // Wait for the state, not for a time: the two threads end on their own.
    for _ in 0..6_000 {
        if matches!(send(addr, "GET", "/a", &[], ""), Ok((200, _, _))) {
            return;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    panic!("the places of the closed connections never came back");
}

/// A handler that panics costs its own client a 500, and gives its place
/// back.
#[test]
fn a_panicking_handler_answers_500_and_the_server_goes_on() {
    let handler: Handler = Arc::new(|r: &Request| match r.path.as_str() {
        "/panic" => panic!("staged by a test"),
        _ => Response::json(200, "1".into()),
    });
    let limits = Limits {
        connections: 1,
        deadline: Duration::from_secs(60),
    };
    let server = Server::start_with("127.0.0.1:0", handler, limits).unwrap();
    let mut statuses = Vec::new();
    for path in ["/panic", "/panic", "/ok"] {
        // The place of the connection before is given back a moment after
        // its answer; until then this one is told 503.
        let mut tries = 0;
        let status = loop {
            match send(server.local_addr(), "GET", path, &[], "") {
                Ok((503, _, _)) | Err(_) if tries < 10_000 => tries += 1,
                Ok((status, _, _)) => break status,
                Err(e) => panic!("{path}: no answer: {e}"),
            }
            std::thread::sleep(Duration::from_millis(1));
        };
        statuses.push(status);
    }
    assert_eq!(statuses, [500, 500, 200]);
}
