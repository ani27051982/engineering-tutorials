//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! A production service would use a real server (hyper, axum, actix); the
//! point here is to stay on the standard library and keep every byte on the
//! wire visible.
//!
//! What a client may take is bounded: the size of a request head and body
//! (checked while reading, not after), the time a request may take to
//! arrive ([`Limits::request_time`]) and the number of open connections
//! ([`Limits::max_connections`]).
//!
//! (Copied from the unique-id-generator lesson; the limits on time and
//! connections, the stricter parser and a few status codes were added here.)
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

/// How much of a refused request is read and dropped before closing, and
/// for how long. Closing with unread bytes makes the kernel send a reset,
/// and the client may lose the answer that says what was wrong.
const DRAIN_BYTES: u64 = 4 * MAX_BODY_BYTES as u64;
const DRAIN_TIME: Duration = Duration::from_secs(5);

/// What one server lets its clients take.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Limits {
    /// Connections open at once; one more gets a `503` and is closed. Keep
    /// it above the calls the bulkheads may hold, or a slow dependency can
    /// take every connection although its pool is bounded.
    pub max_connections: usize,
    /// Time for a whole request to arrive, however slowly its bytes drip in.
    pub request_time: Duration,
}

impl Default for Limits {
    fn default() -> Self {
        Limits {
            max_connections: 512,
            request_time: Duration::from_secs(10),
        }
    }
}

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

/// Why a request could not be read, and the status that says so.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BadRequest {
    /// `400`, `408`, `411`, `413` or `431`.
    pub status: u16,
    /// What was wrong.
    pub message: &'static str,
}

fn bad(status: u16, message: &'static str) -> BadRequest {
    BadRequest { status, message }
}

fn read_failed(e: io::Error) -> BadRequest {
    match e.kind() {
        // A read timeout is `WouldBlock` on Unix and `TimedOut` on Windows.
        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut => {
            bad(408, "the request took too long to arrive")
        }
        _ => bad(400, "the request could not be read"),
    }
}

/// A stream whose reads all share one deadline. A timeout per read would
/// not do: a client that sends one byte now and then never trips it.
struct DeadlineReader<'a> {
    stream: &'a TcpStream,
    deadline: Instant,
}

impl Read for DeadlineReader<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let left = self.deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return Err(io::ErrorKind::TimedOut.into());
        }
        self.stream.set_read_timeout(Some(left))?;
        self.stream.read(buf)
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
            b'%' if i + 2 < b.len() => {
                // Digit by digit: `from_str_radix` would also take "+1".
                let digit = |c: u8| (c as char).to_digit(16);
                match (digit(b[i + 1]), digit(b[i + 2])) {
                    (Some(hi), Some(lo)) => {
                        out.push((hi * 16 + lo) as u8);
                        i += 3;
                    }
                    _ => {
                        out.push(b'%');
                        i += 1;
                    }
                }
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

/// Read one request from `stream`; all of it must arrive within `time`.
pub fn read_request(stream: &TcpStream, time: Duration) -> Result<Request, BadRequest> {
    let mut reader = BufReader::new(DeadlineReader {
        stream,
        deadline: Instant::now() + time,
    });
    // The head is read through a `take`, so a line without an end cannot
    // fill the memory: the reader runs dry at the limit.
    let mut head = reader.by_ref().take(MAX_HEAD_BYTES as u64);
    let mut next_line = || -> Result<String, BadRequest> {
        let mut line = Vec::new();
        head.read_until(b'\n', &mut line).map_err(read_failed)?;
        if line.last() != Some(&b'\n') {
            return Err(if head.limit() == 0 {
                bad(431, "request head too large")
            } else {
                bad(400, "truncated request head")
            });
        }
        line.pop();
        if line.last() == Some(&b'\r') {
            line.pop();
        }
        String::from_utf8(line).map_err(|_| bad(400, "request head is not UTF-8"))
    };
    let line = next_line()?;
    let mut parts = line.split_whitespace();
    let (method, target) = match (parts.next(), parts.next(), parts.next(), parts.next()) {
        (Some(m), Some(t), Some(v), None) if v.starts_with("HTTP/1.") => {
            (m.to_string(), t.to_string())
        }
        _ => return Err(bad(400, "malformed request line")),
    };
    let mut headers: Vec<(String, String)> = Vec::new();
    loop {
        let line = next_line()?;
        if line.is_empty() {
            break;
        }
        let (k, v) = line
            .split_once(':')
            .ok_or_else(|| bad(400, "malformed header"))?;
        // "Content-Length : 5" and folded lines are read differently by
        // different servers, so they are refused rather than guessed at.
        if k.is_empty() || !k.bytes().all(|b| b.is_ascii_graphic()) {
            return Err(bad(400, "malformed header name"));
        }
        headers.push((k.to_ascii_lowercase(), v.trim().to_string()));
    }
    if headers.iter().any(|(k, _)| k == "transfer-encoding") {
        return Err(bad(411, "send a Content-Length, not a Transfer-Encoding"));
    }
    let mut lengths = headers.iter().filter(|(k, _)| k == "content-length");
    let len = match (lengths.next(), lengths.next()) {
        (None, _) => 0,
        (Some((_, v)), None) if !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()) => {
            // Only a number too big for the type can still fail to parse.
            v.parse().unwrap_or(usize::MAX)
        }
        _ => return Err(bad(400, "bad content-length")),
    };
    if len > MAX_BODY_BYTES {
        return Err(bad(413, "body too large"));
    }
    let mut body = Vec::new();
    reader
        .by_ref()
        .take(len as u64)
        .read_to_end(&mut body)
        .map_err(read_failed)?;
    if body.len() < len {
        return Err(bad(400, "truncated body"));
    }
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
        204 => "No Content",
        400 => "Bad Request",
        404 => "Not Found",
        405 => "Method Not Allowed",
        408 => "Request Timeout",
        409 => "Conflict",
        411 => "Length Required",
        413 => "Content Too Large",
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
pub fn write_response(stream: &mut TcpStream, resp: &Response) -> io::Result<()> {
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
    stream.write_all(out.as_bytes())?;
    stream.flush()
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

/// A running HTTP server: one accept thread, one thread per connection.
/// Dropping it (or calling [`Server::shutdown`]) stops accepting and joins
/// the accept thread. The number of connections, and so of threads, is
/// bounded by [`Limits::max_connections`].
pub struct Server {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    accept: Option<JoinHandle<()>>,
}

/// One place in the connection count, given back when the connection's
/// thread ends, however it ends (or when that thread could not start).
struct ConnSlot(Arc<AtomicUsize>);

impl ConnSlot {
    fn take(open: &Arc<AtomicUsize>, max: usize) -> Option<ConnSlot> {
        // Only the accept thread adds, so load-then-add cannot overshoot.
        if open.load(Ordering::SeqCst) >= max {
            return None;
        }
        open.fetch_add(1, Ordering::SeqCst);
        Some(ConnSlot(open.clone()))
    }
}

impl Drop for ConnSlot {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Read one request, answer it, close.
fn serve(stream: &mut TcpStream, handler: &Handler, limits: Limits) {
    // An answer nobody reads must not hold the thread either.
    let _ = stream.set_write_timeout(Some(limits.request_time));
    match read_request(stream, limits.request_time) {
        Ok(req) => {
            // A panic in the handler is a 500 for this client, not a
            // connection that closes without a word.
            let resp = catch_unwind(AssertUnwindSafe(|| handler(&req)))
                .unwrap_or_else(|_| Response::error(500, "internal error"));
            let _ = write_response(stream, &resp);
        }
        Err(e) => {
            let _ = write_response(stream, &Response::error(e.status, e.message));
            let _ = stream.shutdown(Shutdown::Write);
            let rest = DeadlineReader {
                stream,
                deadline: Instant::now() + DRAIN_TIME,
            };
            let _ = io::copy(&mut rest.take(DRAIN_BYTES), &mut io::sink());
        }
    }
}

impl Server {
    /// Bind `addr` (use `127.0.0.1:0` for an OS-chosen port) and serve every
    /// request with `handler`, within the default [`Limits`].
    pub fn start(addr: &str, handler: Handler) -> io::Result<Server> {
        Server::start_with(addr, handler, Limits::default())
    }

    /// Like [`Server::start`], with other limits.
    pub fn start_with(addr: &str, handler: Handler, limits: Limits) -> io::Result<Server> {
        let listener = TcpListener::bind(addr)?;
        let addr = listener.local_addr()?;
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        let accept = thread::spawn(move || {
            let open = Arc::new(AtomicUsize::new(0));
            loop {
                let conn = listener.accept();
                if flag.load(Ordering::SeqCst) {
                    break;
                }
                let Ok((mut stream, _)) = conn else {
                    // Out of file descriptors, for example. The next accept
                    // fails at once too, so wait a little instead of
                    // spinning until a connection closes.
                    thread::sleep(Duration::from_millis(10));
                    continue;
                };
                let Some(slot) = ConnSlot::take(&open, limits.max_connections) else {
                    // These few bytes fit in a new socket's send buffer, so
                    // the accept thread does not block on the client.
                    let busy = Response::error(503, "too many connections")
                        .with_header("Retry-After", "1");
                    let _ = write_response(&mut stream, &busy);
                    continue;
                };
                let handler = handler.clone();
                // `thread::spawn` panics when the system has no thread left,
                // and that would end this accept loop for good. Here the
                // error drops the closure: this one connection is closed and
                // its slot is free again.
                let _ = thread::Builder::new().spawn(move || {
                    let _slot = slot;
                    serve(&mut stream, &handler, limits);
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
        .ok_or_else(|| io::Error::other("no header end"))?;
    let mut lines = head.split("\r\n");
    let status = lines
        .next()
        .and_then(|l| l.split_whitespace().nth(1))
        .and_then(|c| c.parse().ok())
        .ok_or_else(|| io::Error::other("bad status line"))?;
    let headers = lines
        .filter_map(|l| l.split_once(':'))
        .map(|(k, v)| (k.trim().to_ascii_lowercase(), v.trim().to_string()))
        .collect();
    Ok((status, headers, body.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn round_trip(raw: &'static [u8]) -> Result<Request, BadRequest> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            s.write_all(raw).unwrap();
            s.shutdown(Shutdown::Write).unwrap();
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream, Duration::from_secs(30));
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
        let status = |raw| round_trip(raw).unwrap_err().status;
        assert_eq!(status(b"NONSENSE\r\n\r\n"), 400);
        assert_eq!(status(b"GET / HTTP/1.1 more\r\n\r\n"), 400);
        assert_eq!(status(b"GET / HTTP/1.1\r\nno colon\r\n\r\n"), 400);
        assert_eq!(status(b"GET / HTTP/1.1\r\nHost : x\r\n\r\n"), 400);
        assert_eq!(status(b"GET / HTTP/1.1\r\nA: 1\r\n b: 2\r\n\r\n"), 400);
        assert_eq!(status(b"GET /\xff HTTP/1.1\r\n\r\n"), 400);
        assert_eq!(status(b"GET / HTTP/1.1\r\n"), 400, "truncated head");
        assert_eq!(status(b""), 400, "nothing at all");
    }

    #[test]
    fn body_length_must_be_one_plain_number_that_fits() {
        let status = |raw| round_trip(raw).unwrap_err().status;
        for (raw, want) in [
            (&b"GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n"[..], 400),
            (b"GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: +1\r\n\r\na", 400),
            (b"GET / HTTP/1.1\r\nContent-Length:\r\n\r\n", 400),
            (
                b"GET / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nab",
                400,
            ),
            (b"GET / HTTP/1.1\r\nContent-Length: 5\r\n\r\nab", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n", 413),
            (
                b"GET / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n",
                413,
            ),
            (
                b"GET / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n",
                411,
            ),
        ] {
            assert_eq!(status(raw), want, "{}", String::from_utf8_lossy(raw));
        }
    }

    #[test]
    fn a_request_that_is_not_there_in_time_is_a_408() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let _silent = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (stream, _) = listener.accept().unwrap();
        for ms in [0, 10] {
            let e = read_request(&stream, Duration::from_millis(ms)).unwrap_err();
            assert_eq!(e.status, 408, "{ms} ms");
        }
    }

    #[test]
    fn server_round_trip_and_shutdown() {
        let served = Arc::new(AtomicUsize::new(0));
        let count = served.clone();
        let handler: Handler = Arc::new(move |r: &Request| {
            count.fetch_add(1, Ordering::SeqCst);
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
        // Another program may have the port by now, so whether somebody
        // answers there says nothing: count what reached this handler.
        let before = served.load(Ordering::SeqCst);
        let _ = send(addr, "GET", "/", &[], "");
        assert_eq!(
            served.load(Ordering::SeqCst),
            before,
            "stopped server still answers"
        );
    }

    #[test]
    fn the_client_reports_an_answer_that_is_not_http() {
        for answer in ["no header end", "HTTP/1.1\r\n\r\n"] {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            let addr = listener.local_addr().unwrap();
            let server = thread::spawn(move || {
                let (mut s, _) = listener.accept().unwrap();
                read_request(&s, Duration::from_secs(30)).unwrap();
                s.write_all(answer.as_bytes()).unwrap();
            });
            assert!(send(addr, "GET", "/", &[], "").is_err(), "{answer:?}");
            server.join().unwrap();
        }
    }

    #[test]
    fn percent_decoding() {
        assert_eq!(percent_decode("a%2Fb%zz%", false), "a/b%zz%");
        assert_eq!(percent_decode("a+b", false), "a+b");
        assert_eq!(percent_decode("a+b%2B", true), "a b+");
        // A sign is not a hex digit.
        assert_eq!(percent_decode("%+1x", false), "%+1x");
    }

    #[test]
    fn json_escaping_and_responses() {
        assert_eq!(
            json_string("a\"b\\c\nd\r\t\u{1}"),
            "\"a\\\"b\\\\c\\nd\\r\\t\\u0001\""
        );
        let t = Response::text(200, "text/plain", "x".into());
        assert_eq!(t.headers[0].1, "text/plain");
        let r = Response::error(400, "bad \"count\"").with_header("Retry-After", "1");
        assert_eq!(r.body, "{\"error\":\"bad \\\"count\\\"\"}");
        assert_eq!(r.headers[0].0, "Retry-After");
        for s in [
            200, 201, 204, 400, 404, 405, 408, 409, 411, 413, 429, 431, 500, 503, 504, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
    }
}
