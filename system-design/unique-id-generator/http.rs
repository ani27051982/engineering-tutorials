//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding, no keep-alive, no TLS.
//!
//! A client is never trusted with the server's memory, threads or time: the
//! head and the body have a size limit that holds *while* they are read, a
//! request has [`REQUEST_DEADLINE`] to arrive (however slowly its bytes
//! drip in), and at most [`MAX_CONNECTIONS`] connections are open at once.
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
/// Most connections open at once, each with a thread of its own; one more is
/// answered `503` and closed.
pub const MAX_CONNECTIONS: usize = 256;
/// Time a whole request has to arrive, and a whole response to be taken.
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

/// Why a request was turned away before it reached the handler.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Rejected {
    /// The status code to answer with.
    pub status: u16,
    /// What was wrong with the request.
    pub message: &'static str,
}

fn reject<T>(status: u16, message: &'static str) -> Result<T, Rejected> {
    Err(Rejected { status, message })
}

impl From<io::Error> for Rejected {
    fn from(e: io::Error) -> Self {
        let (status, message) = match e.kind() {
            io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock => {
                (408, "the request took too long to arrive")
            }
            _ => (400, "the request was cut short"),
        };
        Rejected { status, message }
    }
}

/// A socket with one deadline for everything read or written through it. A
/// plain read timeout starts again with every byte, so a client sending one
/// byte every few seconds would hold its thread for as long as it likes.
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
/// strings). Invalid escapes are kept as written.
pub fn percent_decode(s: &str, plus: bool) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'%' if i + 2 < b.len() => {
                // Two digits exactly: `from_str_radix` alone also takes "+1".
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

/// One line of the head without its line end. `budget` is what is left of
/// [`MAX_HEAD_BYTES`]: no more than that is ever read, so a line that never
/// ends cannot fill the memory.
fn head_line(reader: &mut impl BufRead, budget: &mut usize) -> Result<String, Rejected> {
    let mut line = Vec::new();
    let n = reader.take(*budget as u64).read_until(b'\n', &mut line)?;
    *budget -= n;
    if line.pop() != Some(b'\n') {
        return if *budget == 0 {
            reject(431, "request head too large")
        } else {
            reject(400, "request head cut short")
        };
    }
    if line.last() == Some(&b'\r') {
        line.pop();
    }
    String::from_utf8(line).or_else(|_| reject(400, "request head is not UTF-8"))
}

/// The body length the headers declare. Anything unclear is refused: a
/// wrong guess would cut the body or read past it.
fn body_length(headers: &[(String, String)]) -> Result<usize, Rejected> {
    if headers.iter().any(|(k, _)| k == "transfer-encoding") {
        return reject(
            411,
            "send a Content-Length; chunked bodies are not supported",
        );
    }
    let mut lengths = headers.iter().filter(|(k, _)| k == "content-length");
    let Some((_, v)) = lengths.next() else {
        return Ok(0);
    };
    if lengths.next().is_some() || v.is_empty() || !v.bytes().all(|b| b.is_ascii_digit()) {
        return reject(400, "bad content-length");
    }
    match v.parse::<usize>() {
        Ok(n) if n <= MAX_BODY_BYTES => Ok(n),
        _ => reject(413, "body too large"), // too many digits for a usize included
    }
}

/// Read one request from `stream`; all of it must arrive before `until`.
pub fn read_request(stream: &TcpStream, until: Instant) -> Result<Request, Rejected> {
    let mut reader = BufReader::new(Timed { stream, until });
    let mut budget = MAX_HEAD_BYTES;
    let line = head_line(&mut reader, &mut budget)?;
    let mut parts = line.split_whitespace();
    let (method, target) = match (parts.next(), parts.next(), parts.next(), parts.next()) {
        (Some(m), Some(t), Some(v), None) if v.starts_with("HTTP/1.") => {
            (m.to_string(), t.to_string())
        }
        _ => return reject(400, "malformed request line"),
    };
    let mut headers = Vec::new();
    loop {
        let l = head_line(&mut reader, &mut budget)?;
        if l.is_empty() {
            break;
        }
        match l.split_once(':') {
            // No space in or around a name: proxies disagree on what
            // "Content-Length : 5" means.
            Some((k, v)) if !k.is_empty() && k.bytes().all(|b| b.is_ascii_graphic()) => {
                headers.push((k.to_ascii_lowercase(), v.trim().to_string()));
            }
            _ => return reject(400, "malformed header"),
        }
    }
    let len = body_length(&headers)?;
    let mut body = Vec::new(); // grows with what arrives, not with what is announced
    if reader.take(len as u64).read_to_end(&mut body)? < len {
        return reject(400, "body shorter than its content-length");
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
        431 => "Request Header Fields Too Large",
        500 => "Internal Server Error",
        503 => "Service Unavailable",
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
    let until = Instant::now() + REQUEST_DEADLINE;
    let mut timed = Timed { stream, until };
    timed.write_all(out.as_bytes())?;
    timed.flush()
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

/// One open connection's place among the allowed ones, given back when it is
/// dropped: also after a panic, and when its thread could not be started.
struct Place(Arc<AtomicUsize>);

impl Drop for Place {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

fn serve(stream: &TcpStream, handler: &Handler, deadline: Duration) {
    let request = read_request(stream, Instant::now() + deadline);
    let resp = match &request {
        // A panic in the handler (the panic hook logs it) costs this one
        // request a 500, not a connection that closes without an answer.
        Ok(req) => catch_unwind(AssertUnwindSafe(|| handler(req)))
            .unwrap_or_else(|_| Response::error(500, "internal error")),
        Err(e) => Response::error(e.status, e.message),
    };
    let written = write_response(stream, &resp);
    if request.is_err() && written.is_ok() {
        // Closing a socket with unread bytes resets it, and the client may
        // never see the answer. So read some of the rest away, not for long.
        let _ = stream.shutdown(Shutdown::Write);
        let until = Instant::now() + Duration::from_secs(1);
        let rest = Timed { stream, until }.take(MAX_BODY_BYTES as u64);
        let _ = io::copy(&mut { rest }, &mut io::sink());
    }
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
        Self::start_with(addr, handler, MAX_CONNECTIONS, REQUEST_DEADLINE)
    }

    fn start_with(
        addr: &str,
        handler: Handler,
        max_connections: usize,
        deadline: Duration,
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
                let Ok(stream) = conn else {
                    // Usually "too many open files": the error stays until a
                    // connection closes, so pause instead of spinning.
                    thread::sleep(Duration::from_millis(10));
                    continue;
                };
                let taken = open.fetch_add(1, Ordering::SeqCst);
                let place = Place(open.clone());
                if taken >= max_connections {
                    let full = Response::error(503, "too many open connections")
                        .with_header("Retry-After", "1");
                    let _ = write_response(&stream, &full);
                    continue;
                }
                let handler = handler.clone();
                // `thread::spawn` panics when the system has no thread left,
                // which would end the accept loop for good. Here only this
                // connection is dropped, and its place given back.
                let _ = thread::Builder::new().spawn(move || {
                    let _place = place;
                    serve(&stream, &handler, deadline);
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

    fn round_trip(raw: &'static [u8]) -> Result<Request, Rejected> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            s.write_all(raw).unwrap();
            s.shutdown(Shutdown::Write).unwrap();
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream, Instant::now() + REQUEST_DEADLINE);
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
        let r = round_trip(b"GET / HTTP/1.0\n\n").unwrap();
        assert_eq!((r.headers.len(), r.body.len()), (0, 0));
    }

    #[test]
    fn rejects_garbage() {
        let status = |raw| round_trip(raw).unwrap_err().status;
        for raw in [
            &b""[..],
            b"NONSENSE\r\n\r\n",
            b"GET / HTTP/1.1 more\r\n\r\n",
            b"GET / HTTP/1.1\r\nno colon\r\n\r\n",
            b"GET / HTTP/1.1\r\nContent-Length : 1\r\n\r\nx",
            b"GET / HTTP/1.1\r\nA: 1\r\n folded: 2\r\n\r\n",
            b"GET / HTTP/1.1\r\n: no name\r\n\r\n",
            b"GET /\xff HTTP/1.1\r\n\r\n",
            b"GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n",
            b"GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n",
            b"GET / HTTP/1.1\r\nContent-Length: +1\r\n\r\nx",
            b"GET / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\nx",
            b"GET / HTTP/1.1\r\nContent-Length: 5\r\n\r\nhel",
            b"GET / HTTP/1.1\r\n",
        ] {
            assert_eq!(status(raw), 400, "{}", String::from_utf8_lossy(raw));
        }
        assert_eq!(
            status(b"GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n"),
            413
        );
        assert_eq!(
            status(b"GET / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n"),
            413
        );
        assert_eq!(
            status(b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n"),
            411
        );
    }

    fn ok_server(max_connections: usize, deadline: Duration) -> Server {
        let handler: Handler = Arc::new(|r: &Request| match r.path.as_str() {
            "/panic" => panic!("a bug in a handler"),
            _ => Response::json(200, "{}".into()),
        });
        Server::start_with("127.0.0.1:0", handler, max_connections, deadline).unwrap()
    }

    fn answer(s: &mut TcpStream) -> String {
        s.set_read_timeout(Some(Duration::from_secs(30))).unwrap();
        let mut out = String::new();
        s.read_to_string(&mut out).unwrap();
        out
    }

    /// The bug: `read_line` read a line without an end into memory, however
    /// long, and only then compared it with the limit. The client here never
    /// sends a newline and keeps the connection open, so an answer can only
    /// come from a limit that holds while reading.
    #[test]
    fn an_endless_line_is_refused_while_it_is_read() {
        let server = ok_server(8, REQUEST_DEADLINE);
        for start in ["", "GET / HTTP/1.1\r\nX: "] {
            let mut s = TcpStream::connect(server.local_addr()).unwrap();
            s.write_all(start.as_bytes()).unwrap();
            s.write_all(&vec![b'a'; MAX_HEAD_BYTES]).unwrap();
            let out = answer(&mut s);
            assert!(out.starts_with("HTTP/1.1 431 "), "{out}");
        }
    }

    /// The bug: the read timeout began anew with every byte. This client
    /// sends a byte well inside any such timeout and never finishes; the
    /// deadline for the whole request ends it.
    #[test]
    fn a_dripping_request_meets_the_deadline() {
        let server = ok_server(8, Duration::from_millis(200));
        let mut s = TcpStream::connect(server.local_addr()).unwrap();
        s.write_all(b"GET / HTTP/1.1\r\nX: ").unwrap();
        let mut drip = s.try_clone().unwrap();
        // Ends when the server has closed the connection.
        let dripper = thread::spawn(move || {
            while drip.write_all(b"a").is_ok() {
                thread::sleep(Duration::from_millis(5));
            }
        });
        let mut status = [0; 13];
        s.set_read_timeout(Some(Duration::from_secs(30))).unwrap();
        s.read_exact(&mut status).unwrap();
        assert_eq!(&status, b"HTTP/1.1 408 ");
        dripper.join().unwrap();
    }

    /// The bug: no limit on connections. With every place taken the next
    /// client gets a 503 at once, and a place that is given back is used again.
    #[test]
    fn connections_over_the_limit_get_503_and_places_come_back() {
        let server = ok_server(2, REQUEST_DEADLINE);
        let addr = server.local_addr();
        let idle: Vec<_> = (0..2).map(|_| TcpStream::connect(addr).unwrap()).collect();
        let mut third = TcpStream::connect(addr).unwrap();
        let out = answer(&mut third);
        assert!(out.starts_with("HTTP/1.1 503 "), "{out}");
        assert!(out.contains("Retry-After: 1\r\n"), "{out}");
        drop(idle);
        // The server notices the closed connections a moment later.
        wait_for(addr, "/", 200);
    }

    /// Ask until the answer has this status (503 while a connection before
    /// still holds the only place), for 30 s at most.
    fn wait_for(addr: SocketAddr, path: &str, status: u16) {
        let give_up = Instant::now() + Duration::from_secs(30);
        while !matches!(send(addr, "GET", path, &[], ""), Ok((s, ..)) if s == status) {
            assert!(Instant::now() < give_up, "no {status} from {path}");
        }
    }

    #[test]
    fn a_panic_in_the_handler_is_a_500_and_frees_its_place() {
        let server = ok_server(1, REQUEST_DEADLINE);
        for _ in 0..3 {
            wait_for(server.local_addr(), "/panic", 500);
            wait_for(server.local_addr(), "/", 200);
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
        // The port is free again and another program may take it at once, but
        // that one would not echo this path.
        let path = "/after-the-end";
        let echoed = send(addr, "GET", path, &[], "").is_ok_and(|r| r.2.contains(path));
        assert!(!echoed, "stopped server still answers");
    }

    #[test]
    fn percent_decoding() {
        assert_eq!(percent_decode("a%2Fb%zz%", false), "a/b%zz%");
        assert_eq!(percent_decode("a+b", false), "a+b");
        assert_eq!(percent_decode("%+1", false), "%+1", "a sign is not a digit");
        assert_eq!(percent_decode("a+b%2B", true), "a b+");
    }

    #[test]
    fn json_escaping_and_responses() {
        assert_eq!(json_string("a\"b\\c\nd\u{1}"), "\"a\\\"b\\\\c\\nd\\u0001\"");
        assert_eq!(json_string("\r\t"), "\"\\r\\t\"");
        let t = Response::text(200, "text/plain", "x".into());
        assert_eq!(t.headers[0].1, "text/plain");
        let r = Response::error(400, "bad \"count\"").with_header("Retry-After", "1");
        assert_eq!(r.body, "{\"error\":\"bad \\\"count\\\"\"}");
        assert_eq!(r.headers[0].0, "Retry-After");
        for s in [
            200, 201, 204, 400, 404, 405, 408, 409, 411, 413, 431, 500, 503, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
    }
}
