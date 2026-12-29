//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! A production service would use a real server (hyper, axum, actix); the
//! point here is to stay on the standard library and keep every byte on the
//! wire visible.
//!
//! What a client may cost the server is bounded: the size of the head and of
//! the body, ten seconds for the whole request to arrive (not per read), and
//! the number of open connections.
//!
//! (Started as a copy of the partitioning-rebalancing lesson's `http.rs`.)
//!
//! Author: Animesh Kumar Dubey

use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Shutdown, SocketAddr, TcpListener, TcpStream};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

/// Largest request head (request line + headers) accepted.
pub const MAX_HEAD_BYTES: usize = 16 * 1024;
/// Largest request body accepted.
pub const MAX_BODY_BYTES: usize = 1024 * 1024;
/// Connections served at the same time (each has a thread); more get a 503.
pub const MAX_CONNECTIONS: usize = 256;
/// Time for a whole request to arrive, and then for the answer to leave.
pub const REQUEST_TIME: Duration = Duration::from_secs(10);

/// A parsed request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Request {
    /// `GET`, `PUT`, ...
    pub method: String,
    /// The path without the query, percent-decoded.
    pub path: String,
    /// Query parameters in order, percent-decoded.
    pub query: Vec<(String, String)>,
    /// Headers with lower-case names.
    pub headers: Vec<(String, String)>,
    /// The body (empty without `Content-Length`).
    pub body: Vec<u8>,
}

impl Request {
    /// The first query parameter called `name`.
    pub fn param(&self, name: &str) -> Option<&str> {
        self.query
            .iter()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.as_str())
    }

    /// The first header called `name` (case-insensitive).
    pub fn header(&self, name: &str) -> Option<&str> {
        let name = name.to_ascii_lowercase();
        self.headers
            .iter()
            .find(|(k, _)| *k == name)
            .map(|(_, v)| v.as_str())
    }
}

fn bad(msg: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, msg.to_string())
}

/// Why a request was not read: the status to answer with, and the reason.
/// Status 0 means that there is nobody to answer (the client connected and
/// left without a word).
pub type ReadError = (u16, &'static str);

/// A stream whose reads and writes all have to finish by one deadline. A
/// time limit per read would let a client hold a thread for as long as it
/// likes by sending one byte now and then.
struct Timed<'a> {
    stream: &'a TcpStream,
    deadline: Instant,
}

impl<'a> Timed<'a> {
    fn new(stream: &'a TcpStream, time: Duration) -> Self {
        Timed {
            stream,
            deadline: Instant::now() + time,
        }
    }

    fn left(&self) -> io::Result<Option<Duration>> {
        let left = self.deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return Err(io::ErrorKind::TimedOut.into());
        }
        Ok(Some(left.max(Duration::from_millis(1))))
    }
}

impl Read for Timed<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.stream.set_read_timeout(self.left()?)?;
        let mut s = self.stream;
        s.read(buf)
    }
}

impl Write for Timed<'_> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.stream.set_write_timeout(self.left()?)?;
        let mut s = self.stream;
        s.write(buf)
    }
    fn flush(&mut self) -> io::Result<()> {
        let mut s = self.stream;
        s.flush()
    }
}

/// A read that failed: too slow, or cut off.
fn read_failed(e: io::Error) -> ReadError {
    match e.kind() {
        io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock => {
            (408, "the request did not arrive in time")
        }
        _ => (400, "request cut off"),
    }
}

/// Decode `%XX` escapes (and `+` as space when `plus` is set, as in query
/// strings). Invalid escapes are kept as written.
pub fn percent_decode(s: &str, plus: bool) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'%' if i + 2 < b.len() && b[i + 1..i + 3].iter().all(u8::is_ascii_hexdigit) => {
                let hex = |c: u8| (c as char).to_digit(16).unwrap_or(0) as u8;
                out.push(hex(b[i + 1]) * 16 + hex(b[i + 2]));
                i += 3;
            }
            b'+' if plus => {
                out.push(b' ');
                i += 1;
            }
            c => {
                out.push(c);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// One line of the head, without its line end. `left` is what remains of
/// [`MAX_HEAD_BYTES`]: never more than that is read, so a line without an
/// end cannot fill the memory.
fn head_line<R: BufRead>(reader: &mut R, left: &mut usize) -> Result<String, ReadError> {
    let mut line = Vec::new();
    let n = reader
        .by_ref()
        .take(*left as u64 + 1)
        .read_until(b'\n', &mut line)
        .map_err(read_failed)?;
    if n > *left {
        return Err((431, "request head too large"));
    }
    if line.pop() != Some(b'\n') {
        return Err(if n == 0 && *left == MAX_HEAD_BYTES {
            (0, "nothing sent")
        } else {
            (400, "request head cut off")
        });
    }
    *left -= n;
    if line.last() == Some(&b'\r') {
        line.pop();
    }
    String::from_utf8(line).map_err(|_| (400, "request head is not UTF-8"))
}

/// Read one request from `stream`; the whole of it has [`REQUEST_TIME`] to
/// arrive.
pub fn read_request(stream: &TcpStream) -> Result<Request, ReadError> {
    read_request_within(stream, REQUEST_TIME)
}

fn read_request_within(stream: &TcpStream, time: Duration) -> Result<Request, ReadError> {
    let mut reader = BufReader::new(Timed::new(stream, time));
    let mut left = MAX_HEAD_BYTES;
    let line = head_line(&mut reader, &mut left)?;
    let mut parts = line.split_whitespace();
    let (method, target) = match (parts.next(), parts.next(), parts.next(), parts.next()) {
        (Some(m), Some(t), Some(v), None) if v.starts_with("HTTP/1.") => {
            (m.to_string(), t.to_string())
        }
        _ => return Err((400, "malformed request line")),
    };
    let mut headers: Vec<(String, String)> = Vec::new();
    loop {
        let l = head_line(&mut reader, &mut left)?;
        if l.is_empty() {
            break;
        }
        let (k, v) = l.split_once(':').ok_or((400, "malformed header"))?;
        if k.is_empty() || k.contains(|c: char| c.is_whitespace()) {
            return Err((400, "malformed header"));
        }
        headers.push((k.to_ascii_lowercase(), v.trim().to_string()));
    }
    if headers.iter().any(|(k, _)| k == "transfer-encoding") {
        return Err((
            411,
            "Transfer-Encoding is not supported, send Content-Length",
        ));
    }
    let mut lengths = headers.iter().filter(|(k, _)| k == "content-length");
    let len = match (lengths.next(), lengths.next()) {
        (None, _) => 0, // no length means no body (RFC 9112, section 6.3)
        (Some((_, v)), None) if !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()) => {
            // Digits only, so a number that does not fit is a huge one.
            v.parse().unwrap_or(usize::MAX)
        }
        _ => return Err((400, "bad Content-Length")),
    };
    if len > MAX_BODY_BYTES {
        return Err((413, "body too large"));
    }
    let mut body = vec![0; len];
    reader.read_exact(&mut body).map_err(read_failed)?;
    let (raw_path, raw_query) = target.split_once('?').unwrap_or((&target, ""));
    let query = raw_query
        .split('&')
        .filter(|p| !p.is_empty())
        .map(|p| {
            let (k, v) = p.split_once('=').unwrap_or((p, ""));
            (percent_decode(k, true), percent_decode(v, true))
        })
        .collect();
    Ok(Request {
        method,
        path: percent_decode(raw_path, false),
        query,
        headers,
        body,
    })
}

/// A response to write.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Response {
    /// Status code.
    pub status: u16,
    /// Extra headers (Content-Type, Content-Length and Connection are added).
    pub headers: Vec<(String, String)>,
    /// The body.
    pub body: String,
}

impl Response {
    /// A JSON response.
    pub fn json(status: u16, body: String) -> Self {
        Response {
            status,
            headers: Vec::new(),
            body,
        }
    }

    /// A plain-text response with an explicit Content-Type (for example the
    /// Prometheus exposition format on `/metrics`).
    pub fn text(status: u16, content_type: &str, body: String) -> Self {
        Response {
            status,
            headers: vec![("Content-Type".to_string(), content_type.to_string())],
            body,
        }
    }

    /// A JSON error body `{"error": "..."}`.
    pub fn error(status: u16, message: &str) -> Self {
        Self::json(status, format!("{{\"error\":{}}}", json_string(message)))
    }

    /// Add a header.
    pub fn with_header(mut self, name: &str, value: &str) -> Self {
        self.headers.push((name.to_string(), value.to_string()));
        self
    }
}

/// The reason phrase for the status codes the services use.
pub fn reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        201 => "Created",
        202 => "Accepted",
        204 => "No Content",
        400 => "Bad Request",
        404 => "Not Found",
        405 => "Method Not Allowed",
        408 => "Request Timeout",
        409 => "Conflict",
        411 => "Length Required",
        413 => "Content Too Large",
        421 => "Misdirected Request",
        429 => "Too Many Requests",
        431 => "Request Header Fields Too Large",
        500 => "Internal Server Error",
        503 => "Service Unavailable",
        504 => "Gateway Timeout",
        _ => "Unknown",
    }
}

/// Write `resp` and close the exchange (`Connection: close`). The
/// Content-Type is `application/json` unless the response sets its own.
pub fn write_response(stream: &TcpStream, resp: &Response) -> io::Result<()> {
    let mut out = format!("HTTP/1.1 {} {}\r\n", resp.status, reason(resp.status));
    if !resp
        .headers
        .iter()
        .any(|(k, _)| k.eq_ignore_ascii_case("content-type"))
    {
        out.push_str("Content-Type: application/json\r\n");
    }
    out.push_str(&format!(
        "Content-Length: {}\r\nConnection: close\r\n",
        resp.body.len()
    ));
    for (k, v) in &resp.headers {
        out.push_str(&format!("{k}: {v}\r\n"));
    }
    out.push_str("\r\n");
    out.push_str(&resp.body);
    let mut w = Timed::new(stream, REQUEST_TIME);
    w.write_all(out.as_bytes())?;
    w.flush()
}

/// `s` as a JSON string literal, with the escapes JSON requires.
pub fn json_string(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

/// A request handler: called on a connection's own thread.
pub type Handler = Arc<dyn Fn(&Request) -> Response + Send + Sync>;

/// Makes the answer for a connection that never became a request (it could
/// not be read, or there were too many): called with the status and reason.
pub type Refuse = Arc<dyn Fn(u16, &str) -> Response + Send + Sync>;

/// Counts one open connection for as long as it lives.
struct Open(Arc<AtomicUsize>);

impl Drop for Open {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Read one request, answer it, close.
fn serve(stream: &TcpStream, handler: &Handler, refuse: &Refuse) {
    let (resp, all_read) = match read_request(stream) {
        // A bug in one request must not take its answer away, and must not
        // go unnoticed.
        Ok(req) => match catch_unwind(AssertUnwindSafe(|| handler(&req))) {
            Ok(resp) => (resp, true),
            Err(_) => (refuse(500, "internal error"), true),
        },
        Err((0, _)) => return,
        Err((status, why)) => (refuse(status, why), false),
    };
    if write_response(stream, &resp).is_err() || all_read {
        return;
    }
    // Closing a socket with unread bytes resets it, and the client may lose
    // the answer: read a little of what is still coming first.
    let _ = stream.shutdown(Shutdown::Write);
    let mut rest = Timed::new(stream, Duration::from_secs(1)).take(4 * MAX_BODY_BYTES as u64);
    let _ = io::copy(&mut rest, &mut io::sink());
}

/// A running HTTP server: one accept thread, one thread per connection (at
/// most [`MAX_CONNECTIONS`]).
/// Dropping it (or calling [`Server::shutdown`]) stops accepting and joins
/// the accept thread.
pub struct Server {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    accept: Option<JoinHandle<()>>,
}

impl Server {
    /// Bind `addr` (use `127.0.0.1:0` for an OS-chosen port) and serve every
    /// request with `handler`.
    pub fn start(addr: &str, handler: Handler) -> io::Result<Server> {
        Server::start_with(addr, handler, Arc::new(Response::error))
    }

    /// Like [`Server::start`]; `refuse` answers what never became a request
    /// (so that a service can count and log it).
    pub fn start_with(addr: &str, handler: Handler, refuse: Refuse) -> io::Result<Server> {
        Server::start_limited(addr, handler, refuse, MAX_CONNECTIONS)
    }

    fn start_limited(
        addr: &str,
        handler: Handler,
        refuse: Refuse,
        max: usize,
    ) -> io::Result<Server> {
        let listener = TcpListener::bind(addr)?;
        let addr = listener.local_addr()?;
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        let accept = thread::spawn(move || {
            let open = Arc::new(AtomicUsize::new(0));
            for conn in listener.incoming() {
                if flag.load(Ordering::SeqCst) {
                    break;
                }
                let Ok(stream) = conn else {
                    // For example out of file descriptors: wait, go on.
                    thread::sleep(Duration::from_millis(20));
                    continue;
                };
                let mine = Open(open.clone());
                if open.fetch_add(1, Ordering::SeqCst) >= max {
                    let _ = write_response(&stream, &refuse(503, "too many connections"));
                    continue;
                }
                let (handler, refuse) = (handler.clone(), refuse.clone());
                // When no thread can start, this connection is dropped and
                // the server goes on.
                let _ = thread::Builder::new().spawn(move || {
                    let _mine = mine;
                    serve(&stream, &handler, &refuse);
                });
            }
        });
        Ok(Server {
            addr,
            stop,
            accept: Some(accept),
        })
    }

    /// The address the server listens on.
    pub fn local_addr(&self) -> SocketAddr {
        self.addr
    }

    /// Stop accepting connections and wait for the accept thread.
    pub fn shutdown(mut self) {
        self.stop_now();
    }

    fn stop_now(&mut self) {
        if let Some(t) = self.accept.take() {
            self.stop.store(true, Ordering::SeqCst);
            // `accept` blocks; one throwaway connection wakes it up so it
            // can see the flag.
            let _ = TcpStream::connect(self.addr);
            let _ = t.join();
        }
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        self.stop_now();
    }
}

/// What [`send`] returns: status code, headers (names in lower case), body.
pub type Reply = (u16, Vec<(String, String)>, String);

/// A minimal client for tests and examples: send one request and return the
/// status code, headers and body.
pub fn send(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
) -> io::Result<Reply> {
    let mut s = TcpStream::connect(addr)?;
    s.set_read_timeout(Some(Duration::from_secs(10)))?;
    let mut req = format!(
        "{method} {target} HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\nContent-Length: {}\r\n",
        body.len()
    );
    for (k, v) in headers {
        req.push_str(&format!("{k}: {v}\r\n"));
    }
    req.push_str("\r\n");
    req.push_str(body);
    s.write_all(req.as_bytes())?;
    let mut raw = String::new();
    s.read_to_string(&mut raw)?;
    let (head, body) = raw
        .split_once("\r\n\r\n")
        .ok_or_else(|| bad("no header end"))?;
    let mut lines = head.split("\r\n");
    let status = lines
        .next()
        .and_then(|l| l.split_whitespace().nth(1))
        .and_then(|c| c.parse().ok())
        .ok_or_else(|| bad("bad status line"))?;
    let headers = lines
        .filter_map(|l| l.split_once(':'))
        .map(|(k, v)| (k.trim().to_ascii_lowercase(), v.trim().to_string()))
        .collect();
    Ok((status, headers, body.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn round_trip(raw: &'static [u8]) -> Result<Request, ReadError> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            s.write_all(raw).unwrap();
            s.shutdown(std::net::Shutdown::Write).unwrap();
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream);
        client.join().unwrap();
        r
    }

    #[test]
    fn parses_line_headers_query_and_body() {
        let r = round_trip(b"PUT /kv/a%20b?w=2&x=hello+world&flag HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\nX-Context: A:1\r\n\r\nhello").unwrap();
        assert_eq!((r.method.as_str(), r.path.as_str()), ("PUT", "/kv/a b"));
        assert_eq!(
            (r.param("w"), r.param("x"), r.param("flag"), r.param("none")),
            (Some("2"), Some("hello world"), Some(""), None)
        );
        assert_eq!(
            (r.header("x-context"), r.header("HOST")),
            (Some("A:1"), Some("x"))
        );
        assert_eq!(r.body, b"hello");
    }

    #[test]
    fn rejects_garbage() {
        assert!(round_trip(b"NONSENSE\r\n\r\n").is_err());
        assert!(round_trip(b"GET / HTTP/1.1\r\nno colon\r\n\r\n").is_err());
        assert!(round_trip(b"GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n").is_err());
        assert!(round_trip(b"GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n").is_err());
        assert!(round_trip(b"GET / HTTP/1.1\r\n").is_err(), "truncated head");
    }

    #[test]
    fn each_kind_of_bad_request_has_its_status() {
        let status = |raw: &'static [u8]| round_trip(raw).unwrap_err().0;
        let long: &'static [u8] = Box::leak(vec![b'a'; MAX_HEAD_BYTES + 1].into_boxed_slice());
        assert_eq!(status(long), 431, "a line without an end is not read on");
        for (raw, want) in [
            (&b""[..], 0),
            (b"GET /", 400),
            (b"GET / x HTTP/1.1\r\n\r\n", 400),
            (b"GET /\xff HTTP/1.1\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nHost : x\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nA: 1\r\n folded: 2\r\n\r\n", 400),
            (
                b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n",
                411,
            ),
            (b"POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n", 400),
            (b"POST / HTTP/1.1\r\nContent-Length: +1\r\n\r\na", 400),
            (
                b"POST / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\na",
                400,
            ),
            (b"POST / HTTP/1.1\r\nContent-Length: 1048577\r\n\r\n", 413),
            (
                b"POST / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n",
                413,
            ),
            (b"POST / HTTP/1.1\r\nContent-Length: 5\r\n\r\nabc", 400),
        ] {
            assert_eq!(status(raw), want, "{:?}", String::from_utf8_lossy(raw));
        }
    }

    #[test]
    fn a_client_that_sends_a_byte_now_and_then_runs_out_of_time() {
        // Every single read is quick; the request as a whole never ends.
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            let _ = s.write_all(b"GET / HTTP/1.1\r\nX: ");
            while s.write_all(b"a").is_ok() {
                thread::sleep(Duration::from_millis(5));
            }
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request_within(&stream, Duration::from_millis(300));
        assert_eq!(r.unwrap_err().0, 408);
        drop(stream);
        client.join().unwrap();
    }

    #[test]
    fn too_many_connections_get_a_503_and_a_panic_a_500() {
        let (entered, seen) = std::sync::mpsc::channel();
        let gate = Arc::new(std::sync::Mutex::new(()));
        let door = gate.clone();
        let handler: Handler = Arc::new(move |r: &Request| {
            match r.path.as_str() {
                "/wait" => {
                    entered.send(()).unwrap();
                    drop(door.lock());
                }
                "/panic" => panic!("on purpose, for the test"),
                _ => {}
            }
            Response::json(200, "{}".into())
        });
        let server =
            Server::start_limited("127.0.0.1:0", handler, Arc::new(Response::error), 2).unwrap();
        let addr = server.local_addr();
        let closed = gate.lock().unwrap();
        let waiting: Vec<_> = (0..2)
            .map(|_| thread::spawn(move || send(addr, "GET", "/wait", &[], "").unwrap().0))
            .collect();
        for _ in 0..2 {
            seen.recv().unwrap();
        }
        // Say nothing, so that the refusal cannot cross with a request.
        let mut third = TcpStream::connect(addr).unwrap();
        let mut answer = String::new();
        third.read_to_string(&mut answer).unwrap();
        assert!(answer.starts_with("HTTP/1.1 503"), "{answer}");
        drop(closed);
        for w in waiting {
            assert_eq!(w.join().unwrap(), 200);
        }
        // The places are free again a moment after the answers.
        let status = |path: &str| loop {
            match send(addr, "GET", path, &[], "") {
                Ok((503, ..)) | Err(_) => thread::yield_now(),
                Ok((status, ..)) => break status,
            }
        };
        assert_eq!(status("/panic"), 500);
        assert_eq!(status("/"), 200, "the server goes on");
    }

    #[test]
    fn server_round_trip_and_shutdown() {
        let handler: Handler = Arc::new(|r: &Request| {
            Response::json(200, format!("{{\"path\":{}}}", json_string(&r.path)))
        });
        let server = Server::start("127.0.0.1:0", handler).unwrap();
        let addr = server.local_addr();
        assert_eq!(addr.ip().to_string(), "127.0.0.1");
        let (status, headers, body) = send(addr, "GET", "/hello", &[("X-A", "1")], "").unwrap();
        assert_eq!((status, body.as_str()), (200, "{\"path\":\"/hello\"}"));
        assert!(headers
            .iter()
            .any(|(k, v)| k == "content-type" && v == "application/json"));
        // A malformed request gets a 400, not a dropped connection.
        let mut s = TcpStream::connect(addr).unwrap();
        s.write_all(b"garbage\r\n\r\n").unwrap();
        let mut out = String::new();
        s.read_to_string(&mut out).unwrap();
        assert!(out.starts_with("HTTP/1.1 400"), "{out}");
        server.shutdown();
        // The port is free again and another program may take it at once, but
        // that one would not echo this path.
        let path = "/after-the-end";
        let echoed = send(addr, "GET", path, &[], "").is_ok_and(|r| r.2.contains(path));
        assert!(!echoed, "stopped server still answers");
    }

    #[test]
    fn percent_decoding() {
        assert_eq!(percent_decode("a%2Fb%zz%", false), "a/b%zz%");
        assert_eq!(
            percent_decode("%+f%4", false),
            "%+f%4",
            "two hex digits or nothing"
        );
        assert_eq!(percent_decode("a+b", false), "a+b");
        assert_eq!(percent_decode("a+b%2B", true), "a b+");
    }

    #[test]
    fn json_escaping_and_responses() {
        assert_eq!(json_string("a\"b\\c\nd\u{1}"), "\"a\\\"b\\\\c\\nd\\u0001\"");
        let t = Response::text(200, "text/plain", "x".into());
        assert_eq!(t.headers[0].1, "text/plain");
        let r = Response::error(400, "bad \"count\"").with_header("Retry-After", "1");
        assert_eq!(r.body, "{\"error\":\"bad \\\"count\\\"\"}");
        assert_eq!(r.headers[0].0, "Retry-After");
        for s in [
            200, 201, 204, 400, 404, 405, 409, 421, 408, 411, 413, 429, 431, 500, 503, 504, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
    }
}
