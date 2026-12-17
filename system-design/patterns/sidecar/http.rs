//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! A production service would use a real server (hyper, axum, actix); the
//! point here is to stay on the standard library and keep every byte on the
//! wire visible.
//!
//! (Copied from the bulkhead lesson; the request keeps its raw target so a
//! proxy can forward it unchanged, `401`, `403` and `502` are added to the
//! reason phrases, and [`send_with_deadline`] is the upstream client a proxy
//! needs: a connect timeout and one deadline for the whole exchange.)
//!
//! Author: Animesh Kumar Dubey

use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::Duration;

/// Largest request head (request line + headers) accepted.
pub const MAX_HEAD_BYTES: usize = 16 * 1024;
/// Largest request body accepted.
pub const MAX_BODY_BYTES: usize = 1024 * 1024;

/// A parsed request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Request {
    /// `GET`, `PUT`, ...
    pub method: String,
    /// The request target exactly as received (path and query, still
    /// percent-encoded), so a proxy can forward it byte for byte.
    pub raw_target: String,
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

/// Read one request from `stream`.
pub fn read_request(stream: &mut TcpStream) -> io::Result<Request> {
    let mut reader = BufReader::new(stream);
    let mut head_bytes = 0;
    let mut line = String::new();
    reader.read_line(&mut line)?;
    head_bytes += line.len();
    let mut parts = line.split_whitespace();
    let (method, target) = match (parts.next(), parts.next(), parts.next()) {
        (Some(m), Some(t), Some(v)) if v.starts_with("HTTP/1.") => (m.to_string(), t.to_string()),
        _ => return Err(bad("malformed request line")),
    };
    let mut headers = Vec::new();
    loop {
        line.clear();
        let n = reader.read_line(&mut line)?;
        head_bytes += n;
        if n == 0 || head_bytes > MAX_HEAD_BYTES {
            return Err(bad("request head too large or truncated"));
        }
        let l = line.trim_end_matches(['\r', '\n']);
        if l.is_empty() {
            break;
        }
        let (k, v) = l.split_once(':').ok_or_else(|| bad("malformed header"))?;
        headers.push((k.trim().to_ascii_lowercase(), v.trim().to_string()));
    }
    let len: usize = match headers.iter().find(|(k, _)| k == "content-length") {
        Some((_, v)) => v.parse().map_err(|_| bad("bad content-length"))?,
        None => 0,
    };
    if len > MAX_BODY_BYTES {
        return Err(bad("body too large"));
    }
    let mut body = vec![0; len];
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
        raw_target: target.clone(),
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
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        405 => "Method Not Allowed",
        409 => "Conflict",
        429 => "Too Many Requests",
        500 => "Internal Server Error",
        502 => "Bad Gateway",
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
        // Framing is ours: a forwarded length or connection header would
        // contradict the body we actually send.
        if k.eq_ignore_ascii_case("content-length") || k.eq_ignore_ascii_case("connection") {
            continue;
        }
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
        let listener = TcpListener::bind(addr)?;
        let addr = listener.local_addr()?;
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        let accept = thread::spawn(move || {
            for conn in listener.incoming() {
                if flag.load(Ordering::SeqCst) {
                    break;
                }
                let Ok(mut stream) = conn else { continue };
                let handler = handler.clone();
                thread::spawn(move || {
                    // A client that connects and sends nothing must not
                    // hold a thread forever.
                    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
                    let _ = stream.set_nodelay(true);
                    let resp = match read_request(&mut stream) {
                        Ok(req) => handler(&req),
                        Err(e) => Response::error(400, &e.to_string()),
                    };
                    let _ = write_response(&mut stream, &resp);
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

/// Why an upstream exchange failed, as a proxy needs to know it: a refused or
/// unreachable connection is safe to retry on another endpoint even for a
/// `POST` (nothing was sent), a timeout is not.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SendError {
    /// The TCP connection could not be made (refused, unreachable, or the
    /// connect timeout passed).
    Connect,
    /// Connected, but no complete answer before the deadline.
    Timeout,
    /// Connected, but the answer was not valid HTTP or the peer reset.
    Protocol,
}

impl SendError {
    /// A short label for logs and metrics.
    pub fn as_str(self) -> &'static str {
        match self {
            SendError::Connect => "connect_failure",
            SendError::Timeout => "timeout",
            SendError::Protocol => "protocol_error",
        }
    }
}

/// A minimal client for tests and examples: send one request and return the
/// status code, headers and body (10 s deadline).
pub fn send(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
) -> io::Result<Reply> {
    send_with_deadline(addr, method, target, headers, body, Duration::from_secs(10))
        .map_err(|e| io::Error::other(e.as_str()))
}

/// Send one request with a single deadline for connect, write and the whole
/// answer (not per read: a peer that drips one byte at a time still ends at
/// the deadline). This is the upstream client of the sidecar.
pub fn send_with_deadline(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
    timeout: Duration,
) -> Result<Reply, SendError> {
    let deadline = std::time::Instant::now() + timeout;
    let timeout = timeout.max(Duration::from_millis(1));
    let mut s = TcpStream::connect_timeout(&addr, timeout).map_err(|_| SendError::Connect)?;
    let _ = s.set_nodelay(true);
    let mut req = format!(
        "{method} {target} HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\nContent-Length: {}\r\n",
        body.len()
    );
    for (k, v) in headers {
        req.push_str(&format!("{k}: {v}\r\n"));
    }
    req.push_str("\r\n");
    req.push_str(body);
    let left = |d: std::time::Instant| d.saturating_duration_since(std::time::Instant::now());
    if left(deadline).is_zero() {
        return Err(SendError::Timeout);
    }
    s.set_write_timeout(Some(left(deadline).max(Duration::from_millis(1))))
        .map_err(|_| SendError::Protocol)?;
    s.write_all(req.as_bytes()).map_err(|e| classify(&e))?;
    let mut raw = Vec::new();
    let mut buf = [0u8; 8192];
    loop {
        let rest = left(deadline);
        if rest.is_zero() {
            return Err(SendError::Timeout);
        }
        s.set_read_timeout(Some(rest))
            .map_err(|_| SendError::Protocol)?;
        match s.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => raw.extend_from_slice(&buf[..n]),
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(classify(&e)),
        }
    }
    let raw = String::from_utf8_lossy(&raw);
    let (head, body) = raw.split_once("\r\n\r\n").ok_or(SendError::Protocol)?;
    let mut lines = head.split("\r\n");
    let status = lines
        .next()
        .and_then(|l| l.split_whitespace().nth(1))
        .and_then(|c| c.parse().ok())
        .ok_or(SendError::Protocol)?;
    let headers = lines
        .filter_map(|l| l.split_once(':'))
        .map(|(k, v)| (k.trim().to_ascii_lowercase(), v.trim().to_string()))
        .collect();
    Ok((status, headers, body.to_string()))
}

fn classify(e: &io::Error) -> SendError {
    match e.kind() {
        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut => SendError::Timeout,
        _ => SendError::Protocol,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn round_trip(raw: &'static [u8]) -> io::Result<Request> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            s.write_all(raw).unwrap();
            s.shutdown(std::net::Shutdown::Write).unwrap();
        });
        let (mut stream, _) = listener.accept().unwrap();
        let r = read_request(&mut stream);
        client.join().unwrap();
        r
    }

    #[test]
    fn parses_line_headers_query_and_body() {
        let r = round_trip(b"PUT /kv/a%20b?w=2&x=hello+world&flag HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\nX-Context: A:1\r\n\r\nhello").unwrap();
        assert_eq!((r.method.as_str(), r.path.as_str()), ("PUT", "/kv/a b"));
        assert_eq!(r.raw_target, "/kv/a%20b?w=2&x=hello+world&flag");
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
    fn deadline_client_classifies_failures() {
        // Nobody listens on a port we bound and dropped: connect failure.
        let free = TcpListener::bind("127.0.0.1:0")
            .unwrap()
            .local_addr()
            .unwrap();
        assert_eq!(
            send_with_deadline(free, "GET", "/", &[], "", Duration::from_millis(500)),
            Err(SendError::Connect)
        );
        // A peer that accepts and never answers: timeout at the deadline.
        let quiet = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = quiet.local_addr().unwrap();
        let held = thread::spawn(move || quiet.accept().map(|(s, _)| s));
        assert_eq!(
            send_with_deadline(addr, "GET", "/", &[], "", Duration::from_millis(50)),
            Err(SendError::Timeout)
        );
        drop(held.join().unwrap());
        // A peer that answers garbage: protocol error.
        let junk = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = junk.local_addr().unwrap();
        let t = thread::spawn(move || {
            let (mut s, _) = junk.accept().unwrap();
            let mut b = [0u8; 256];
            let _ = s.read(&mut b);
            s.write_all(b"nonsense").unwrap();
        });
        assert_eq!(
            send_with_deadline(addr, "GET", "/", &[], "", Duration::from_secs(5)),
            Err(SendError::Protocol)
        );
        t.join().unwrap();
        assert_eq!(SendError::Timeout.as_str(), "timeout");
    }

    #[test]
    fn forwarded_length_and_connection_headers_are_not_duplicated() {
        let handler: Handler = Arc::new(|_: &Request| {
            Response::json(200, "{}".into())
                .with_header("Content-Length", "999")
                .with_header("Connection", "keep-alive")
        });
        let server = Server::start("127.0.0.1:0", handler).unwrap();
        let (status, headers, body) = send(server.local_addr(), "GET", "/", &[], "").unwrap();
        assert_eq!((status, body.as_str()), (200, "{}"));
        let lens: Vec<_> = headers
            .iter()
            .filter(|(k, _)| k == "content-length")
            .collect();
        assert_eq!(lens.len(), 1);
        assert_eq!(lens[0].1, "2");
    }

    #[test]
    fn percent_decoding() {
        assert_eq!(percent_decode("a%2Fb%zz%", false), "a/b%zz%");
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
            200, 201, 204, 400, 401, 403, 404, 405, 409, 429, 500, 502, 503, 504, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
    }
}
