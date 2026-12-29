//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! A production service would use a real server (hyper, axum, actix); the
//! point here is to stay on the standard library and keep every byte on the
//! wire visible. What a client can take is bounded all the same: the head
//! and the body in bytes, the whole request in time, the open connections
//! in number.
//!
//! (Began as a copy of the bulkhead lesson's `http.rs`.)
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
/// The whole request must have arrived this long after the connection was
/// accepted; the answer may take as long again to be read.
pub const REQUEST_DEADLINE: Duration = Duration::from_secs(10);
/// Connections served at once, each on its own thread; one more is answered
/// `503` and closed.
pub const MAX_CONNECTIONS: usize = 256;

/// Stack of a connection's thread. A handler here needs little, and the
/// default (2 MiB) times [`MAX_CONNECTIONS`] would reserve half a gigabyte.
const STACK_BYTES: usize = 256 * 1024;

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

/// Why a request was not read, and the status that says so.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Refused {
    /// `400`, `408`, `411`, `413` or `431`.
    pub status: u16,
    /// The reason, for the client.
    pub message: &'static str,
}

fn refuse(status: u16, message: &'static str) -> Refused {
    Refused { status, message }
}

/// The connection, read with whatever is left of the request's time. A plain
/// read timeout would start again with every byte, so a client sending one
/// byte at a time could hold its thread for hours.
struct Timed<'a> {
    stream: &'a TcpStream,
    until: Instant,
}

impl Read for Timed<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let left = self.until.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return Err(io::ErrorKind::TimedOut.into());
        }
        self.stream.set_read_timeout(Some(left))?;
        let mut stream = self.stream;
        stream.read(buf)
    }
}

fn read_failed(e: io::Error) -> Refused {
    match e.kind() {
        io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock => {
            refuse(408, "the request took too long to arrive")
        }
        _ => refuse(400, "the request was cut off"),
    }
}

/// One line of the head, without its line end. `left` is what remains of
/// [`MAX_HEAD_BYTES`]; it bounds the read itself, so a line without an end
/// is never collected in memory.
fn head_line(reader: &mut impl BufRead, left: &mut usize) -> Result<String, Refused> {
    let mut line = Vec::new();
    let n = reader
        .take(*left as u64)
        .read_until(b'\n', &mut line)
        .map_err(read_failed)?;
    *left -= n;
    if line.pop() != Some(b'\n') {
        return Err(if *left == 0 {
            refuse(431, "request head too large")
        } else {
            refuse(400, "the request was cut off")
        });
    }
    if line.last() == Some(&b'\r') {
        line.pop();
    }
    String::from_utf8(line).map_err(|_| refuse(400, "the request head is not UTF-8"))
}

/// The body's length from the headers (0 without a `Content-Length`).
fn body_length(headers: &[(String, String)]) -> Result<usize, Refused> {
    if headers.iter().any(|(k, _)| k == "transfer-encoding") {
        return Err(refuse(411, "send a Content-Length, not chunks"));
    }
    let mut lengths = headers.iter().filter(|(k, _)| k == "content-length");
    let Some((_, v)) = lengths.next() else {
        return Ok(0);
    };
    if lengths.next().is_some() || v.is_empty() || !v.bytes().all(|b| b.is_ascii_digit()) {
        return Err(refuse(400, "bad content-length"));
    }
    match v.parse() {
        Ok(n) if n <= MAX_BODY_BYTES => Ok(n),
        _ => Err(refuse(413, "body too large")),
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

/// Read one request from `stream`, all of it within `time`.
pub fn read_request(stream: &TcpStream, time: Duration) -> Result<Request, Refused> {
    let mut reader = BufReader::new(Timed {
        stream,
        until: Instant::now() + time,
    });
    let mut left = MAX_HEAD_BYTES;
    let line = head_line(&mut reader, &mut left)?;
    let mut parts = line.split_whitespace();
    let (method, target) = match (parts.next(), parts.next(), parts.next(), parts.next()) {
        (Some(m), Some(t), Some(v), None) if v.starts_with("HTTP/1.") => {
            (m.to_string(), t.to_string())
        }
        _ => return Err(refuse(400, "malformed request line")),
    };
    let mut headers = Vec::new();
    loop {
        let line = head_line(&mut reader, &mut left)?;
        if line.is_empty() {
            break;
        }
        // A space in or before the name (or a folded line) could make two
        // readers of the same bytes see different headers.
        match line.split_once(':') {
            Some((k, v)) if !k.is_empty() && !k.contains([' ', '\t']) => {
                headers.push((k.to_ascii_lowercase(), v.trim().to_string()))
            }
            _ => return Err(refuse(400, "malformed header")),
        }
    }
    let mut body = vec![0; body_length(&headers)?];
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
        204 => "No Content",
        400 => "Bad Request",
        404 => "Not Found",
        405 => "Method Not Allowed",
        408 => "Request Timeout",
        409 => "Conflict",
        411 => "Length Required",
        413 => "Content Too Large",
        422 => "Unprocessable Entity",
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

/// A running HTTP server: one accept thread, one thread per connection (at
/// most [`MAX_CONNECTIONS`]). Dropping it (or calling [`Server::shutdown`])
/// stops accepting and joins the accept thread.
pub struct Server {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    accept: Option<JoinHandle<()>>,
}

/// One open connection in the count, taken out again when it ends, however
/// it ends.
struct Slot(Arc<AtomicUsize>);

impl Slot {
    fn take(open: &Arc<AtomicUsize>) -> Option<Slot> {
        // Only the accept thread adds, so this cannot pass the limit.
        if open.load(Ordering::SeqCst) >= MAX_CONNECTIONS {
            return None;
        }
        open.fetch_add(1, Ordering::SeqCst);
        Some(Slot(open.clone()))
    }
}

impl Drop for Slot {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

fn serve(mut stream: TcpStream, handler: &Handler) {
    let _ = stream.set_write_timeout(Some(REQUEST_DEADLINE));
    match read_request(&stream, REQUEST_DEADLINE) {
        Ok(req) => {
            // A bug in a handler costs its own request a 500, nothing else.
            let resp = catch_unwind(AssertUnwindSafe(|| handler(&req)))
                .unwrap_or_else(|_| Response::error(500, "internal error"));
            let _ = write_response(&mut stream, &resp);
        }
        Err(r) => {
            let _ = write_response(&mut stream, &Response::error(r.status, r.message));
            // Closing with bytes unread resets the connection, and the
            // client may never see the answer: read on for a moment.
            let _ = stream.shutdown(Shutdown::Write);
            let rest = Timed {
                stream: &stream,
                until: Instant::now() + Duration::from_secs(1),
            };
            let _ = io::copy(&mut rest.take(4 * MAX_BODY_BYTES as u64), &mut io::sink());
        }
    }
}

impl Server {
    /// Bind `addr` (use `127.0.0.1:0` for an OS-chosen port) and serve every
    /// request with `handler`.
    pub fn start(addr: &str, handler: Handler) -> io::Result<Server> {
        let listener = TcpListener::bind(addr)?;
        let addr = listener.local_addr()?;
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        let open = Arc::new(AtomicUsize::new(0));
        let accept = thread::spawn(move || {
            for conn in listener.incoming() {
                if flag.load(Ordering::SeqCst) {
                    break;
                }
                let Ok(mut stream) = conn else {
                    // Out of file descriptors, for example: wait for some
                    // connections to end instead of spinning.
                    thread::sleep(Duration::from_millis(50));
                    continue;
                };
                let Some(slot) = Slot::take(&open) else {
                    let _ = stream.set_write_timeout(Some(Duration::from_millis(100)));
                    let busy = Response::error(503, "too many connections");
                    let _ = write_response(&mut stream, &busy.with_header("Retry-After", "1"));
                    continue;
                };
                let handler = handler.clone();
                // `thread::spawn` panics when the system has no thread left,
                // and would end this accept thread with it. Here the closure
                // is dropped instead, which closes this one connection.
                let _ = thread::Builder::new()
                    .stack_size(STACK_BYTES)
                    .spawn(move || {
                        let _slot = slot;
                        serve(stream, &handler);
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

    fn round_trip(raw: &'static [u8]) -> Result<Request, Refused> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            s.write_all(raw).unwrap();
            s.shutdown(std::net::Shutdown::Write).unwrap();
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream, REQUEST_DEADLINE);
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
        for raw in [
            &b"NONSENSE\r\n\r\n"[..],
            b"GET / HTTP/1.1 more\r\n\r\n",
            b"GET / HTTP/1.1\r\nno colon\r\n\r\n",
            b"GET / HTTP/1.1\r\nX-A : 1\r\n\r\n",
            b"GET / HTTP/1.1\r\nX-A: 1\r\n folded: 2\r\n\r\n",
            b"GET / HTTP/1.1\r\nX-A: \xff\r\n\r\n",
            b"GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n",
            b"GET / HTTP/1.1\r\nContent-Length: +5\r\n\r\nhello",
            b"GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n",
            b"GET / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\nh",
            b"POST / HTTP/1.1\r\nContent-Length: 9\r\n\r\nshort",
            b"GET / HTTP/1.1\r\n",
            b"",
        ] {
            assert_eq!(status(raw), 400, "{}", String::from_utf8_lossy(raw));
        }
        for raw in [
            &b"GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n"[..],
            b"GET / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n",
        ] {
            assert_eq!(status(raw), 413);
        }
        assert_eq!(
            status(b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n"),
            411
        );
    }

    #[test]
    fn the_whole_request_shares_one_deadline() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let mut client = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (stream, _) = listener.accept().unwrap();
        // One byte whenever the server might be about to give up waiting for
        // it: every single read is quick, the request never ends.
        let dripping = thread::spawn(move || {
            while client.write_all(b"x").is_ok() {
                thread::sleep(Duration::from_millis(5));
            }
        });
        let r = read_request(&stream, Duration::from_millis(100));
        assert_eq!(r.unwrap_err().status, 408);
        drop(stream);
        dripping.join().unwrap();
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
    fn a_panicking_handler_answers_500_and_the_server_goes_on() {
        let handler: Handler = Arc::new(|r: &Request| {
            assert_ne!(r.path, "/bug", "expected in this test");
            Response::json(200, "{}".into())
        });
        let server = Server::start("127.0.0.1:0", handler).unwrap();
        let get = |path| send(server.local_addr(), "GET", path, &[], "").unwrap().0;
        assert_eq!((get("/bug"), get("/ok")), (500, 200));
    }

    #[test]
    fn percent_decoding() {
        assert_eq!(percent_decode("a%2Fb%zz%", false), "a/b%zz%");
        assert_eq!(percent_decode("a+b", false), "a+b");
        assert_eq!(percent_decode("%+1%2", false), "%+1%2");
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
            200, 201, 204, 400, 404, 405, 408, 409, 411, 413, 422, 429, 431, 500, 503, 504, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
    }
}
