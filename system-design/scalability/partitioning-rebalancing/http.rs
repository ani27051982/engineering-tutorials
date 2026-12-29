//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! A production service would use a real server (hyper, axum, actix); the
//! point here is to stay on the standard library and keep every byte on the
//! wire visible. What a client sends is bounded in size ([`MAX_HEAD_BYTES`],
//! [`MAX_BODY_BYTES`]), in time ([`REQUEST_TIMEOUT`]) and in connections
//! ([`MAX_CONNECTIONS`]), and a request that is not understood is refused
//! ([`Refusal`]), never guessed at.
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
/// Time a whole request has to arrive, and a whole answer to be taken.
pub const REQUEST_TIMEOUT: Duration = Duration::from_secs(10);
/// Connections served at once (each has a thread); more get a `503`.
pub const MAX_CONNECTIONS: usize = 256;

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

/// A request the HTTP layer refuses before any handler sees it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Refusal {
    /// The status to answer with.
    pub status: u16,
    /// What is wrong, for the error body.
    pub message: &'static str,
}

fn refuse<T>(status: u16, message: &'static str) -> Result<T, Refusal> {
    Err(Refusal { status, message })
}

/// What a failed read says about the request.
fn read_failed(e: &io::Error) -> Refusal {
    let (status, message) = match e.kind() {
        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut => {
            (408, "the request took too long to arrive")
        }
        _ => (400, "the request was cut off"),
    };
    Refusal { status, message }
}

/// A connection whose reads and writes all end by one deadline. A timeout
/// per read would let a client that sends a byte now and then hold its
/// thread for as long as it likes.
struct Timed<'a> {
    stream: &'a TcpStream,
    until: Instant,
}

impl Timed<'_> {
    fn left(&self) -> io::Result<Option<Duration>> {
        let left = self.until.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return Err(io::ErrorKind::TimedOut.into());
        }
        Ok(Some(left))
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
    let hex = |b: u8| (b as char).to_digit(16).map(|d| d as u8);
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        let escape = match (b[i], b.get(i + 1), b.get(i + 2)) {
            (b'%', Some(&h), Some(&l)) => hex(h).zip(hex(l)),
            _ => None,
        };
        if let Some((h, l)) = escape {
            out.push(h * 16 + l);
            i += 3;
            continue;
        }
        out.push(if plus && b[i] == b'+' { b' ' } else { b[i] });
        i += 1;
    }
    String::from_utf8(out).ok()
}

/// One line of the head without its line end; `left` is what the head may
/// still use, checked while reading, so an endless line is not buffered.
/// `None` at the end of the stream.
fn read_head_line(reader: &mut impl BufRead, left: &mut usize) -> Result<Option<String>, Refusal> {
    let mut line = Vec::new();
    let n = reader
        .take(*left as u64 + 1)
        .read_until(b'\n', &mut line)
        .map_err(|e| read_failed(&e))?;
    if n == 0 {
        return Ok(None);
    }
    if n > *left {
        return refuse(431, "request head too large");
    }
    *left -= n;
    if line.pop() != Some(b'\n') {
        return refuse(400, "the request was cut off");
    }
    if line.last() == Some(&b'\r') {
        line.pop();
    }
    match String::from_utf8(line) {
        Ok(l) => Ok(Some(l)),
        Err(_) => refuse(400, "the request head is not UTF-8"),
    }
}

fn body_length(headers: &[(String, String)]) -> Result<usize, Refusal> {
    let all = |name: &str| headers.iter().filter(move |(k, _)| k == name).count();
    if all("transfer-encoding") > 0 {
        // Ignoring it would store an empty value for a chunked body.
        return refuse(
            411,
            "Transfer-Encoding is not supported, send Content-Length",
        );
    }
    if all("content-length") > 1 {
        return refuse(400, "more than one Content-Length");
    }
    let Some((_, v)) = headers.iter().find(|(k, _)| k == "content-length") else {
        return Ok(0);
    };
    if v.is_empty() || !v.bytes().all(|b| b.is_ascii_digit()) {
        return refuse(400, "bad Content-Length");
    }
    match v.parse::<usize>() {
        Ok(n) if n <= MAX_BODY_BYTES => Ok(n),
        _ => refuse(413, "body too large (at most 1 MiB)"),
    }
}

/// Read one request from `stream`, which has `timeout` to arrive. `None`
/// if the client closed the connection without sending anything.
pub fn read_request(stream: &TcpStream, timeout: Duration) -> Result<Option<Request>, Refusal> {
    let mut reader = BufReader::new(Timed {
        stream,
        until: Instant::now() + timeout,
    });
    let mut left = MAX_HEAD_BYTES;
    let Some(line) = read_head_line(&mut reader, &mut left)? else {
        return Ok(None);
    };
    let parts: Vec<&str> = line.split(' ').collect();
    let (method, target) = match parts.as_slice() {
        [m, t, v] if !m.is_empty() && !t.is_empty() && v.starts_with("HTTP/1.") => (*m, *t),
        _ => return refuse(400, "malformed request line"),
    };
    let mut headers = Vec::new();
    loop {
        let Some(l) = read_head_line(&mut reader, &mut left)? else {
            return refuse(400, "the request was cut off");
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
    reader.read_exact(&mut body).map_err(|e| read_failed(&e))?;
    let (raw_path, raw_query) = target.split_once('?').unwrap_or((target, ""));
    let query: Option<Vec<(String, String)>> = raw_query
        .split('&')
        .filter(|p| !p.is_empty())
        .map(|p| {
            let (k, v) = p.split_once('=').unwrap_or((p, ""));
            Some((percent_decode(k, true)?, percent_decode(v, true)?))
        })
        .collect();
    let (Some(path), Some(query)) = (percent_decode(raw_path, false), query) else {
        return refuse(400, "the path is not UTF-8");
    };
    Ok(Some(Request {
        method: method.to_string(),
        path,
        query,
        headers,
        body,
    }))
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
    let mut w = Timed {
        stream,
        until: Instant::now() + REQUEST_TIMEOUT,
    };
    w.write_all(out.as_bytes())?;
    w.flush()
}

/// After a refusal the client may still be sending. Closing with unread
/// bytes resets the connection and can destroy the answer on its way, so
/// say that nothing more comes and read a bounded rest away first.
fn finish_refused(stream: &TcpStream) {
    let _ = stream.shutdown(Shutdown::Write);
    let rest = Timed {
        stream,
        until: Instant::now() + Duration::from_secs(1),
    };
    let _ = io::copy(&mut rest.take(2 * MAX_BODY_BYTES as u64), &mut io::sink());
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

/// Makes the answer to a request the HTTP layer refused, or whose handler
/// panicked (`500`).
pub type RefusalHandler = Arc<dyn Fn(&Refusal) -> Response + Send + Sync>;

/// Gives a connection's place back when its thread ends, however it ends.
struct Place(Arc<AtomicUsize>);

impl Drop for Place {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

fn serve(stream: &TcpStream, handler: &Handler, refused: &RefusalHandler) {
    match read_request(stream, REQUEST_TIMEOUT) {
        Ok(None) => {}
        Ok(Some(req)) => {
            let resp = catch_unwind(AssertUnwindSafe(|| handler(&req))).unwrap_or_else(|_| {
                refused(&Refusal {
                    status: 500,
                    message: "internal error",
                })
            });
            let _ = write_response(stream, &resp);
        }
        Err(r) => {
            let _ = write_response(stream, &refused(&r));
            finish_refused(stream);
        }
    }
}

/// A running HTTP server: one accept thread, one thread per connection, at
/// most [`MAX_CONNECTIONS`] of them.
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
        let refused = |r: &Refusal| Response::error(r.status, r.message);
        Server::start_with(addr, handler, Arc::new(refused))
    }

    /// [`Server::start`], with `refused` making the answers to requests that
    /// never reach `handler` (so a service can count and log them too).
    pub fn start_with(addr: &str, handler: Handler, refused: RefusalHandler) -> io::Result<Server> {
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
                let Ok(stream) = conn else {
                    // Out of file descriptors, for example: wait for some
                    // to come back instead of spinning.
                    thread::sleep(Duration::from_millis(10));
                    continue;
                };
                let place = Place(open.clone());
                if open.fetch_add(1, Ordering::SeqCst) >= MAX_CONNECTIONS {
                    let _ = stream.set_nonblocking(true); // never wait here
                    let busy = Refusal {
                        status: 503,
                        message: "too many connections",
                    };
                    let _ = write_response(&stream, &refused(&busy));
                    continue;
                }
                let (handler, refused) = (handler.clone(), refused.clone());
                // If no thread can start, the closure is dropped and with it
                // the connection and its place; the server goes on.
                let _ = thread::Builder::new().spawn(move || {
                    let _place = place;
                    serve(&stream, &handler, &refused);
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

    fn round_trip(raw: &'static [u8]) -> Result<Request, Refusal> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            let _ = s.write_all(raw);
            let _ = s.shutdown(Shutdown::Write);
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream, REQUEST_TIMEOUT);
        client.join().unwrap();
        r.map(|r| r.expect("a request"))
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
    fn refuses_what_it_does_not_understand() {
        for (raw, status) in [
            (&b"NONSENSE\r\n\r\n"[..], 400),
            (b"GET /a b HTTP/1.1\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nno colon\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nContent-Length : 5\r\n\r\nhello", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nContent-Length: +5\r\n\r\nhello", 400),
            (
                b"PUT / HTTP/1.1\r\nContent-Length: 5\r\nContent-Length: 2\r\n\r\nhello",
                400,
            ),
            (b"GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n", 413),
            (
                b"PUT / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n",
                413,
            ),
            (
                b"PUT / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n1\r\na\r\n0\r\n\r\n",
                411,
            ),
            (b"GET / HTTP/1.1\r\n", 400),
            (b"GET / HTTP/1.1\r\nHost: x", 400),
            (b"PUT / HTTP/1.1\r\nContent-Length: 9\r\n\r\ncut", 400),
            (b"GET /%FF HTTP/1.1\r\n\r\n", 400),
            (b"GET /?k=%FE HTTP/1.1\r\n\r\n", 400),
            (b"GET /\xff HTTP/1.1\r\n\r\n", 400),
        ] {
            let got = round_trip(raw).map(|r| r.path).map_err(|r| r.status);
            assert_eq!(got, Err(status), "{}", String::from_utf8_lossy(raw));
        }
    }

    #[test]
    fn a_slow_request_runs_into_its_deadline() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let mut client = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        client.write_all(b"GET / HT").unwrap(); // and then nothing
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream, Duration::from_millis(50));
        assert_eq!(r.unwrap_err().status, 408);
        // Reads after the deadline fail even though bytes are there.
        client.write_all(b"TP/1.1\r\n\r\n").unwrap();
        let r = read_request(&stream, Duration::ZERO);
        assert_eq!(r.unwrap_err().status, 408);
    }

    #[test]
    fn a_panicking_handler_answers_500_and_the_server_goes_on() {
        let handler: Handler = Arc::new(|r: &Request| {
            assert_ne!(r.path, "/panic", "asked to");
            Response::json(200, "{}".into())
        });
        let server = Server::start("127.0.0.1:0", handler).unwrap();
        let addr = server.local_addr();
        assert_eq!(send(addr, "GET", "/panic", &[], "").unwrap().0, 500);
        assert_eq!(send(addr, "GET", "/", &[], "").unwrap().0, 200);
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
        let ok = |s: &str, plus| percent_decode(s, plus).unwrap();
        assert_eq!(ok("a%2Fb%zz%", false), "a/b%zz%");
        assert_eq!(ok("%+5%41", false), "%+5A");
        assert_eq!(ok("a+b", false), "a+b");
        assert_eq!(ok("a+b%2B", true), "a b+");
        assert_eq!(ok("%C3%A9", false), "\u{e9}");
        assert_eq!(percent_decode("%C3", false), None);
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
            200, 201, 204, 400, 404, 405, 408, 409, 411, 413, 421, 429, 431, 500, 503, 504, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
    }
}
