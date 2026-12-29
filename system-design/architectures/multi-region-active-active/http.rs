//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! What a client can make the server do is bounded: 16 KiB of request head
//! (checked while it is read), 1 MiB of body, 10 seconds for the whole
//! request to arrive, and [`MAX_CONNECTIONS`] connections at a time.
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
/// Most connections served at the same time; one more is answered 503.
pub const MAX_CONNECTIONS: usize = 256;
/// The whole request must arrive within this time.
pub const REQUEST_DEADLINE: Duration = Duration::from_secs(10);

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

/// Why a request could not be read: the status to answer with and why.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReadError {
    /// 400, 408, 411, 413 or 431; 0 if the client left without a word (no
    /// answer is due).
    pub status: u16,
    /// What is wrong.
    pub message: &'static str,
}

fn refuse<T>(status: u16, message: &'static str) -> Result<T, ReadError> {
    Err(ReadError { status, message })
}

impl From<io::Error> for ReadError {
    fn from(e: io::Error) -> Self {
        let (status, message) = match e.kind() {
            io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock => {
                (408, "the request did not arrive in time")
            }
            io::ErrorKind::InvalidData => (400, "the request head is not UTF-8 text"),
            _ => (400, "the request was cut short"),
        };
        ReadError { status, message }
    }
}

/// A socket read with one deadline for everything: a client that sends one
/// byte now and then cannot hold a thread longer than that.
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
        self.stream.read(buf)
    }
}

/// One line of the head, without its line end. `left` is what remains of
/// [`MAX_HEAD_BYTES`]; never more than that is read.
fn head_line(reader: &mut impl BufRead, left: &mut usize) -> Result<String, ReadError> {
    let mut line = String::new();
    let n = reader.take(*left as u64).read_line(&mut line)?;
    if !line.ends_with('\n') {
        return if n == *left {
            refuse(431, "the request head is too large")
        } else if n == 0 {
            refuse(0, "closed")
        } else {
            refuse(400, "the request was cut short")
        };
    }
    *left -= n;
    line.truncate(line.trim_end_matches(['\r', '\n']).len());
    Ok(line)
}

/// The body length, from headers with lower-case names.
fn body_length(headers: &[(String, String)]) -> Result<usize, ReadError> {
    if headers.iter().any(|(k, _)| k == "transfer-encoding") {
        return refuse(411, "send a Content-Length, not a Transfer-Encoding");
    }
    let mut lengths = headers.iter().filter(|(k, _)| k == "content-length");
    let Some((_, v)) = lengths.next() else {
        return Ok(0);
    };
    if lengths.next().is_some() {
        return refuse(400, "more than one Content-Length");
    }
    if v.is_empty() || !v.bytes().all(|b| b.is_ascii_digit()) {
        return refuse(400, "bad Content-Length");
    }
    match v.parse::<usize>() {
        Ok(n) if n <= MAX_BODY_BYTES => Ok(n),
        _ => refuse(413, "the body is too large"),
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
                let hex = std::str::from_utf8(&b[i + 1..i + 3])
                    .ok()
                    .filter(|h| h.bytes().all(|c| c.is_ascii_hexdigit()))
                    .and_then(|h| u8::from_str_radix(h, 16).ok());
                match hex {
                    Some(v) => {
                        out.push(v);
                        i += 3;
                    }
                    None => {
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

/// Read one request from `stream`; all of it must arrive before `within`
/// is over.
pub fn read_request(stream: &TcpStream, within: Duration) -> Result<Request, ReadError> {
    let mut reader = BufReader::new(Timed {
        stream,
        until: Instant::now() + within,
    });
    let mut left = MAX_HEAD_BYTES;
    let line = head_line(&mut reader, &mut left)?;
    let mut parts = line.split_whitespace();
    let (method, target) = match (parts.next(), parts.next(), parts.next(), parts.next()) {
        (Some(m), Some(t), Some(v), None) if v.starts_with("HTTP/1.") => {
            (m.to_string(), t.to_string())
        }
        _ => return refuse(400, "malformed request line"),
    };
    let mut headers = Vec::new();
    loop {
        let l = match head_line(&mut reader, &mut left) {
            Err(e) if e.status == 0 => return refuse(400, "the request was cut short"),
            other => other?,
        };
        if l.is_empty() {
            break;
        }
        match l.split_once(':') {
            Some((k, v)) if !k.is_empty() && !k.contains(char::is_whitespace) => {
                headers.push((k.to_ascii_lowercase(), v.trim().to_string()));
            }
            _ => return refuse(400, "malformed header"),
        }
    }
    let mut body = vec![0; body_length(&headers)?];
    reader.read_exact(&mut body)?;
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

/// Counts one open connection for as long as it lives.
struct Slot(Arc<AtomicUsize>);

impl Drop for Slot {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Answer the one request of a connection.
fn serve(mut stream: TcpStream, handler: &Handler, within: Duration) {
    let _ = stream.set_write_timeout(Some(within));
    match read_request(&stream, within) {
        Ok(req) => {
            // A bug in the handler costs one answer, not a silent hang-up.
            let resp = catch_unwind(AssertUnwindSafe(|| handler(&req))).unwrap_or_else(|_| {
                eprintln!("{{\"level\":\"error\",\"msg\":\"the handler panicked\"}}");
                Response::error(500, "internal error")
            });
            let _ = write_response(&mut stream, &resp);
        }
        Err(e) if e.status == 0 => {}
        Err(e) => {
            let _ = write_response(&mut stream, &Response::error(e.status, e.message));
            // Closing with unread input makes the kernel reset the connection,
            // which can destroy the answer on its way: read a little more.
            let _ = stream.shutdown(Shutdown::Write);
            let rest = Timed {
                stream: &stream,
                until: Instant::now() + Duration::from_millis(500),
            };
            let _ = io::copy(&mut rest.take(MAX_BODY_BYTES as u64), &mut io::sink());
        }
    }
}

/// A running HTTP server: one accept thread, one thread per connection.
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
        Server::start_with(addr, handler, MAX_CONNECTIONS, REQUEST_DEADLINE)
    }

    /// [`Server::start`] with its own limits.
    pub fn start_with(
        addr: &str,
        handler: Handler,
        max_connections: usize,
        within: Duration,
    ) -> io::Result<Server> {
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
                    // Out of file descriptors, most likely: wait for some to
                    // be closed instead of spinning.
                    thread::sleep(Duration::from_millis(10));
                    continue;
                };
                let slot = Slot(open.clone());
                if open.fetch_add(1, Ordering::SeqCst) >= max_connections {
                    let _ = stream.set_write_timeout(Some(Duration::from_millis(100)));
                    let full = Response::error(503, "too many connections");
                    let _ = write_response(&mut stream, &full.with_header("Retry-After", "1"));
                    continue;
                }
                let handler = handler.clone();
                // If no thread can be started, this connection is dropped and
                // the next one gets its chance.
                let _ = thread::Builder::new().spawn(move || {
                    let _slot = slot;
                    serve(stream, &handler, within);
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
        for (raw, code) in [
            (&b"NONSENSE\r\n\r\n"[..], 400),
            (b"GET / HTTP/1.1 x\r\n\r\n", 400),
            (b"GET /\xff HTTP/1.1\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nno colon\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nHost : x\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: +1\r\n\r\na", 400),
            (
                b"GET / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\na",
                400,
            ),
            (b"GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n", 413),
            (
                b"GET / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n",
                413,
            ),
            (
                b"PUT / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n",
                411,
            ),
            (b"GET / HTTP/1.1\r\n", 400),
            (b"GET / HT", 400),
            (b"PUT / HTTP/1.1\r\nContent-Length: 9\r\n\r\nhalf", 400),
            (b"", 0),
        ] {
            assert_eq!(status(raw), code, "{}", String::from_utf8_lossy(raw));
        }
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
        assert!(
            send(addr, "GET", "/", &[], "").is_err(),
            "stopped server still answers"
        );
    }

    #[test]
    fn percent_decoding() {
        assert_eq!(percent_decode("a%2Fb%zz%", false), "a/b%zz%");
        assert_eq!(percent_decode("%+1", false), "%+1");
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
            200, 201, 204, 400, 404, 405, 408, 409, 411, 413, 429, 431, 500, 503, 504,
        ] {
            assert_ne!(reason(s), "Unknown", "{s}");
        }
        assert_eq!(reason(418), "Unknown");
    }
}
