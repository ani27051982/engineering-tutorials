//! What slow, greedy and broken clients can do to the server: raw bytes over
//! real sockets.
//!
//! No test asserts how long something takes. Where a test has to wait it
//! waits for a condition, or for the server to answer.
//!
//! Author: Animesh Kumar Dubey

use cost_aware_eviction::http::{send, Handler, Limits, Response, Server, MAX_BODY_BYTES};
use std::io::{Read, Write};
use std::net::TcpStream;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

fn server(limits: Limits) -> Server {
    let handler: Handler = Arc::new(|r| match r.path.as_str() {
        "/panic" => panic!("a bug in the handler (this test wants it)"),
        _ => Response::json(200, "{}".into()),
    });
    Server::start_with("127.0.0.1:0", handler, limits).expect("bind")
}

fn connect(s: &Server) -> TcpStream {
    let c = TcpStream::connect(s.addr()).expect("connect");
    let patience = Some(Duration::from_secs(30));
    c.set_read_timeout(patience).expect("timeout");
    c
}

/// Everything the server sends until it closes the connection.
fn answer(mut c: &TcpStream) -> String {
    let mut out = Vec::new();
    // An error here means that the connection was cut: what came counts.
    let _ = c.read_to_end(&mut out);
    String::from_utf8_lossy(&out).into_owned()
}

fn healthy(s: &Server) -> bool {
    send(s.addr(), "GET", "/", &[], "").is_ok_and(|(status, _, _)| status == 200)
}

fn wait_until(what: &str, done: impl Fn() -> bool) {
    let start = Instant::now();
    while !done() {
        assert!(start.elapsed() < Duration::from_secs(30), "never: {what}");
        thread::sleep(Duration::from_millis(2));
    }
}

/// One byte now and then keeps every single read short. Only a deadline for
/// the whole request ends it.
#[test]
fn a_request_that_trickles_in_is_cut_off() {
    let s = server(Limits {
        time: Duration::from_millis(200),
        ..Limits::default()
    });
    let c = connect(&s);
    let answered = AtomicBool::new(false);
    thread::scope(|scope| {
        scope.spawn(|| {
            for _ in 0..500 {
                let sent = (&c).write_all(b"x");
                if sent.is_err() || answered.load(Ordering::SeqCst) {
                    break;
                }
                thread::sleep(Duration::from_millis(10));
            }
            let _ = c.shutdown(std::net::Shutdown::Write);
        });
        let reply = answer(&c);
        answered.store(true, Ordering::SeqCst);
        assert!(reply.starts_with("HTTP/1.1 408 "), "{reply}");
    });
    // Silence is cut off as well.
    assert!(answer(&connect(&s)).starts_with("HTTP/1.1 408 "));
    assert!(healthy(&s));
}

#[test]
fn a_connection_over_the_limit_gets_a_503_and_the_places_come_back() {
    let s = server(Limits {
        connections: 2,
        ..Limits::default()
    });
    let silent = [connect(&s), connect(&s)];
    wait_until("both connections are open", || s.open_connections() == 2);
    assert!(answer(&connect(&s)).starts_with("HTTP/1.1 503 "));
    drop(silent);
    wait_until("both places are free", || s.open_connections() == 0);
    assert!(healthy(&s));
}

/// `thread::spawn` panics when the system has no thread left. In the accept
/// loop that ended the service while its process stayed alive. Here the
/// system refuses because of an impossible stack.
#[test]
fn a_thread_that_cannot_start_costs_one_connection_and_not_the_service() {
    let s = server(Limits {
        stack_bytes: 1 << 60,
        ..Limits::default()
    });
    for _ in 0..3 {
        assert_eq!(answer(&connect(&s)), "", "closed without an answer");
    }
    wait_until("no place is lost", || s.open_connections() == 0);
}

#[test]
fn a_panic_in_the_handler_is_answered_with_500() {
    let s = server(Limits::default());
    for _ in 0..3 {
        let (status, _, body) = send(s.addr(), "GET", "/panic", &[], "").expect("an answer");
        assert_eq!(
            (status, body.as_str()),
            (500, "{\"error\":\"internal error\"}")
        );
    }
    assert!(healthy(&s));
    wait_until("no place is lost", || s.open_connections() == 0);
}

/// The answer to a refused request must arrive although the client is still
/// sending.
#[test]
fn a_refused_request_gets_its_answer() {
    let s = server(Limits::default());
    let c = connect(&s);
    let part = vec![b'x'; MAX_BODY_BYTES as usize / 4];
    let head = format!(
        "PUT / HTTP/1.1\r\ncontent-length: {}\r\n\r\n",
        12 * part.len()
    );
    (&c).write_all(head.as_bytes()).expect("send the head");
    (&c).write_all(&part).expect("send a part");
    let mut status = [0; 13];
    (&c).read_exact(&mut status).expect("an answer");
    assert_eq!(&status, b"HTTP/1.1 413 ");
    // A server that closed right after its answer would cut the client off.
    for _ in 1..12 {
        (&c).write_all(&part).expect("the server takes the rest");
    }
    assert!(answer(&c).ends_with('}'), "the whole answer");
    let long = "x".repeat(100_000);
    let (status, _, _) = send(s.addr(), "GET", "/", &[("x-long", &long)], "").expect("an answer");
    assert_eq!(status, 431);
    let c = connect(&s);
    (&c).write_all(b"PUT / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n1\r\nx\r\n0\r\n\r\n")
        .expect("send");
    assert!(answer(&c).starts_with("HTTP/1.1 411 "));
    assert!(healthy(&s));
}
