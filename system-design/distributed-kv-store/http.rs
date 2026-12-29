//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! What it does insist on is limits, because one client must not be able to
//! stop the store for the others: 16 KB of request head and 1 MB of body,
//! both checked while reading; 10 s for the whole request to arrive and 10 s
//! for the answer to leave; 256 connections at a time. A request it cannot
//! read gets a clear 4xx, never a guess.
//!
//! A production service would use a real server (hyper, axum, actix); the
//! point here is to stay on the standard library and keep every byte on the
//! wire visible.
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

/// How much one client may take.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Limits {
    /// Connections served at a time; one more gets a 503 at once.
    pub connections: usize,
    /// Time for a whole request to arrive.
    pub request: Duration,
    /// Time for the whole answer to be taken by the client.
    pub answer: Duration,
}

impl Default for Limits {
    /// 256 connections, 10 s for the request, 10 s for the answer.
    fn default() -> Self {
        Limits {
            connections: 256,
            request: Duration::from_secs(10),
            answer: Duration::from_secs(10),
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

/// A request that is answered without asking the handler.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Refusal {
    /// The status to answer with.
    pub status: u16,
    /// Why, for the error body.
    pub message: String,
}

fn refuse(status: u16, message: &str) -> Refusal {
    Refusal {
        status,
        message: message.to_string(),
    }
}

fn read_failed(e: &io::Error) -> Refusal {
    match e.kind() {
        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut => {
            refuse(408, "the request took too long to arrive")
        }
        _ => refuse(400, "the request was cut short"),
    }
}

/// A socket with one deadline for everything read or written through it. A
/// timeout per read alone would let a client hold a thread for as long as it
/// likes, one byte at a time.
struct Timed<'a> {
    stream: &'a TcpStream,
    until: Instant,
}

impl Timed<'_> {
    fn left(&self) -> io::Result<Option<Duration>> {
        match self.until.checked_duration_since(Instant::now()) {
            Some(d) if !d.is_zero() => Ok(Some(d)),
            _ => Err(io::ErrorKind::TimedOut.into()),
        }
    }
}

impl Read for Timed<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.stream.set_read_timeout(self.left()?)?;
        self.stream.read(buf)
    }
}

impl Write for Timed<'_> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.stream.set_write_timeout(self.left()?)?;
        self.stream.write(buf)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.stream.flush()
    }
}

/// Decode `%XX` escapes (and `+` as space when `plus` is set, as in query
/// strings). Invalid escapes are kept as written. `None` if the result is
/// not UTF-8: replacing the bad bytes would make different keys the same.
pub fn percent_decode(s: &str, plus: bool) -> Option<String> {
    let hex = |b: u8| char::from(b).to_digit(16).map(|d| d as u8);
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let (Some(hi), Some(lo)) = (hex(b[i + 1]), hex(b[i + 2])) {
                out.push(hi * 16 + lo);
                i += 3;
                continue;
            }
        }
        out.push(if plus && b[i] == b'+' { b' ' } else { b[i] });
        i += 1;
    }
    String::from_utf8(out).ok()
}

/// One line of the head without its line end. `left` is what remains of
/// [`MAX_HEAD_BYTES`]; no more than that is ever read or kept.
fn head_line(reader: &mut impl BufRead, left: &mut usize) -> Result<String, Refusal> {
    let mut raw = Vec::new();
    let n = reader
        .take(*left as u64)
        .read_until(b'\n', &mut raw)
        .map_err(|e| read_failed(&e))?;
    *left -= n;
    if raw.pop() != Some(b'\n') {
        return Err(match *left {
            0 => refuse(431, "the request head is larger than 16 KB"),
            _ => refuse(400, "the request was cut short"),
        });
    }
    if raw.last() == Some(&b'\r') {
        raw.pop();
    }
    String::from_utf8(raw).map_err(|_| refuse(400, "the request head is not UTF-8"))
}

/// The body's length, from exactly one well-formed `Content-Length` or none.
fn body_length(headers: &[(String, String)]) -> Result<usize, Refusal> {
    if headers.iter().any(|(k, _)| k == "transfer-encoding") {
        // Reading a chunked body as "no body" would store an empty value.
        return Err(refuse(
            411,
            "Transfer-Encoding is not supported, send a Content-Length",
        ));
    }
    let mut lengths = headers.iter().filter(|(k, _)| k == "content-length");
    let Some((_, v)) = lengths.next() else {
        return Ok(0);
    };
    if lengths.next().is_some() || v.is_empty() || !v.bytes().all(|b| b.is_ascii_digit()) {
        return Err(refuse(400, "bad Content-Length"));
    }
    match v.parse::<usize>() {
        Ok(n) if n <= MAX_BODY_BYTES => Ok(n),
        _ => Err(refuse(413, "the body is larger than 1 MB")),
    }
}

/// Read one request from `stream`; all of it must arrive within `time`.
pub fn read_request(stream: &TcpStream, time: Duration) -> Result<Request, Refusal> {
    let mut reader = BufReader::new(Timed {
        stream,
        until: Instant::now() + time,
    });
    let mut left = MAX_HEAD_BYTES;
    let line = head_line(&mut reader, &mut left)?;
    let parts: Vec<&str> = line.split(' ').collect();
    let (method, target) = match parts[..] {
        [m, t, v] if !m.is_empty() && t.starts_with('/') && v.starts_with("HTTP/1.") => (m, t),
        _ => return Err(refuse(400, "malformed request line")),
    };
    let mut headers = Vec::new();
    loop {
        let l = head_line(&mut reader, &mut left)?;
        if l.is_empty() {
            break;
        }
        // No blank may stand in or around the name: proxies disagree about
        // what such a line means.
        let (k, v) = l
            .split_once(':')
            .filter(|(k, _)| !k.is_empty() && k.bytes().all(|b| b.is_ascii_graphic()))
            .ok_or_else(|| refuse(400, "malformed header"))?;
        headers.push((k.to_ascii_lowercase(), v.trim().to_string()));
    }
    let len = body_length(&headers)?;
    let mut body = Vec::new();
    reader
        .take(len as u64)
        .read_to_end(&mut body)
        .map_err(|e| read_failed(&e))?;
    if body.len() < len {
        return Err(refuse(400, "the request was cut short"));
    }
    let decode = |s: &str, plus: bool| {
        percent_decode(s, plus).ok_or_else(|| refuse(400, "the target is not valid UTF-8"))
    };
    let (raw_path, raw_query) = target.split_once('?').unwrap_or((target, ""));
    let mut query = Vec::new();
    for p in raw_query.split('&').filter(|p| !p.is_empty()) {
        let (k, v) = p.split_once('=').unwrap_or((p, ""));
        query.push((decode(k, true)?, decode(v, true)?));
    }
    Ok(Request {
        method: method.to_string(),
        path: decode(raw_path, false)?,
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
        431 => "Request Header Fields Too Large",
        500 => "Internal Server Error",
        503 => "Service Unavailable",
        _ => "Unknown",
    }
}

/// Write `resp` and close the exchange (`Connection: close`). The
/// Content-Type is `application/json` unless the response sets its own.
pub fn write_response(stream: &mut impl Write, resp: &Response) -> io::Result<()> {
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

/// Counts one open connection for as long as it lives, also if its thread
/// panics.
struct Slot(Arc<AtomicUsize>);

impl Slot {
    fn take(open: &Arc<AtomicUsize>) -> Slot {
        open.fetch_add(1, Ordering::SeqCst);
        Slot(open.clone())
    }
}

impl Drop for Slot {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Serve one connection: one request, one answer.
fn serve(stream: &TcpStream, handler: &Handler, limits: Limits) {
    let request = read_request(stream, limits.request);
    let resp = match &request {
        // A bug that panics costs this request an answer of 500, not more.
        Ok(req) => catch_unwind(AssertUnwindSafe(|| handler(req))).unwrap_or_else(|_| {
            eprintln!(
                "the handler panicked: {} {}",
                req.method,
                json_string(&req.path)
            );
            Response::error(500, "internal error")
        }),
        Err(r) => Response::error(r.status, &r.message),
    };
    let mut out = Timed {
        stream,
        until: Instant::now() + limits.answer,
    };
    if write_response(&mut out, &resp).is_ok() && request.is_err() {
        // Closing with unread bytes resets the connection, and the client
        // may lose the answer that says why. So read some of the rest away.
        let _ = stream.shutdown(Shutdown::Write);
        let rest = Timed {
            stream,
            until: Instant::now() + Duration::from_secs(2),
        };
        let _ = io::copy(&mut rest.take(4 * MAX_BODY_BYTES as u64), &mut io::sink());
    }
}

/// A running HTTP server: one accept thread and one thread per connection,
/// up to [`Limits::connections`]. Dropping it (or calling
/// [`Server::shutdown`]) stops accepting and joins the accept thread.
pub struct Server {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    accept: Option<JoinHandle<()>>,
}

impl Server {
    /// Bind `addr` (use `127.0.0.1:0` for an OS-chosen port) and serve every
    /// request with `handler`, under the default [`Limits`].
    pub fn start(addr: &str, handler: Handler) -> io::Result<Server> {
        Server::start_with(addr, handler, Limits::default())
    }

    /// [`Server::start`] with other limits.
    pub fn start_with(addr: &str, handler: Handler, limits: Limits) -> io::Result<Server> {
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
                    // Out of file descriptors, say. It passes when some
                    // connections close; a busy loop would not help.
                    thread::sleep(Duration::from_millis(20));
                    continue;
                };
                if open.load(Ordering::SeqCst) >= limits.connections {
                    // The answer fits the empty send buffer, so this does
                    // not wait for the client.
                    let _ = stream.set_write_timeout(Some(Duration::from_millis(50)));
                    let busy = Response::error(503, "too many connections")
                        .with_header("Retry-After", "1");
                    let _ = write_response(&mut &stream, &busy);
                    continue;
                }
                let (slot, handler) = (Slot::take(&open), handler.clone());
                // If the system has no thread left, `spawn` fails and drops
                // the closure, which closes this connection and frees its
                // slot. The others go on.
                let _ = thread::Builder::new().spawn(move || {
                    let _slot = slot;
                    serve(&stream, &handler, limits);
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

    /// `round_trip` for a request that must be refused: the status.
    fn refused(raw: &[u8]) -> u16 {
        match round_trip(raw) {
            Err(r) => r.status,
            Ok(req) => panic!("accepted {req:?}"),
        }
    }

    fn round_trip(raw: &[u8]) -> Result<Request, Refusal> {
        let raw = raw.to_vec();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            // The server may refuse and close before it has read it all.
            let _ = s.write_all(&raw);
            let _ = s.shutdown(Shutdown::Write);
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream, Duration::from_secs(10));
        drop(stream);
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
        for raw in [
            "NONSENSE\r\n\r\n",
            "GET / HTTP/1.1 extra\r\n\r\n",
            "GET http://x/ HTTP/1.1\r\n\r\n",
            "GET / HTTP/1.1\r\nno colon\r\n\r\n",
            "GET / HTTP/1.1\r\nHost : x\r\n\r\n",
            "GET / HTTP/1.1\r\n folded: x\r\n\r\n",
            "GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n",
            "GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n",
            "GET / HTTP/1.1\r\nContent-Length: +1\r\n\r\nx",
            "GET / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nxx",
            "GET / HTTP/1.1\r\n",
            "PUT /kv/k HTTP/1.1\r\nContent-Length: 9\r\n\r\nshort",
            "GET /kv/%FF HTTP/1.1\r\n\r\n",
            "GET /kv/k?consistency=%FF HTTP/1.1\r\n\r\n",
            "",
        ] {
            assert_eq!(refused(raw.as_bytes()), 400, "{raw:?}");
        }
        assert_eq!(refused(b"GET /\xFF HTTP/1.1\r\n\r\n"), 400);
        for huge in ["1048577", "99999999", "99999999999999999999999"] {
            let raw = format!("PUT /kv/k HTTP/1.1\r\nContent-Length: {huge}\r\n\r\n");
            assert_eq!(refused(raw.as_bytes()), 413, "{huge}");
        }
    }

    /// The limit holds while the head is read, whether one line never ends
    /// or there are too many lines.
    #[test]
    fn an_endless_head_is_cut_off_at_the_limit() {
        let line = vec![b'a'; 4 * MAX_HEAD_BYTES];
        assert_eq!(refused(&line), 431);
        let many = format!("GET / HTTP/1.1\r\n{}", "X-A: 1\r\n".repeat(4_000));
        assert_eq!(refused(many.as_bytes()), 431);
        let fits = format!(
            "GET / HTTP/1.1\r\nX-A: {}\r\n\r\n",
            "a".repeat(MAX_HEAD_BYTES - 25)
        );
        assert_eq!(fits.len(), MAX_HEAD_BYTES);
        assert!(round_trip(fits.as_bytes()).is_ok());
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
        let decode = |s, plus| percent_decode(s, plus).unwrap();
        assert_eq!(decode("a%2Fb%zz%", false), "a/b%zz%");
        assert_eq!(decode("a+b", false), "a+b");
        assert_eq!(decode("a+b%2B", true), "a b+");
        assert_eq!(decode("%+1", false), "%+1", "a sign is no hex digit");
        assert_eq!(decode("%C3%A9", false), "\u{e9}");
        assert_eq!(percent_decode("%FF", false), None);
    }

    #[test]
    fn json_escaping_and_responses() {
        assert_eq!(json_string("a\"b\\c\nd\u{1}"), "\"a\\\"b\\\\c\\nd\\u0001\"");
        let r = Response::error(400, "bad \"count\"").with_header("Retry-After", "1");
        assert_eq!(r.body, "{\"error\":\"bad \\\"count\\\"\"}");
        assert_eq!(r.headers[0].0, "Retry-After");
        for s in [
            200, 201, 204, 400, 404, 405, 408, 409, 411, 413, 431, 500, 503, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
        let t = Response::text(200, "text/plain", "x".into());
        assert_eq!(t.headers[0].1, "text/plain");
    }
}
