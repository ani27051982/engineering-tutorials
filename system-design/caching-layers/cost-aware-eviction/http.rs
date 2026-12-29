//! A small HTTP/1.1 layer on `std::net`: one request per connection,
//! `Content-Length` bodies, no keep-alive, no TLS. Enough for this lesson's
//! service and its tests, with every byte on the wire visible.
//!
//! What a client can use up is limited ([`Limits`] and the constants below):
//! the connections open at once, the time a request may take to arrive, the
//! head and the body. A production service would use a real server.
//!
//! Author: Animesh Kumar Dubey

use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Shutdown, SocketAddr, TcpListener, TcpStream};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

/// Largest request line plus headers accepted.
pub const MAX_HEAD_BYTES: u64 = 16 * 1024;
/// Largest request body accepted.
pub const MAX_BODY_BYTES: u64 = 1024 * 1024;
/// Pause after a connection could not be accepted.
const ACCEPT_PAUSE: Duration = Duration::from_millis(50);

/// What one server gives its clients at most.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Limits {
    /// Connections open at once; each has a thread. One more gets a 503.
    pub connections: usize,
    /// Time for the whole request to arrive, and again for the client to
    /// take the answer. A limit per read would not do: a client that sends
    /// one byte every few seconds never reaches it.
    pub time: Duration,
    /// Stack of a connection's thread.
    pub stack_bytes: usize,
}

impl Default for Limits {
    fn default() -> Self {
        Limits {
            connections: 256,
            time: Duration::from_secs(10),
            stack_bytes: 2 * 1024 * 1024,
        }
    }
}

/// Headers as `(name in lower case, value)`.
pub type Headers = Vec<(String, String)>;

/// The value of header `name` (lower case).
pub fn header<'a>(headers: &'a Headers, name: &str) -> Option<&'a str> {
    let found = headers.iter().find(|(k, _)| k == name);
    found.map(|(_, v)| v.as_str())
}

/// A parsed request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Request {
    /// `GET`, `PUT`, ...
    pub method: String,
    /// The path without the query.
    pub path: String,
    /// Query parameters, in order.
    pub query: Vec<(String, String)>,
    /// The headers.
    pub headers: Headers,
    /// The body (empty without `Content-Length`).
    pub body: Vec<u8>,
}

impl Request {
    /// The text of query parameter `name`, if it is there. `?name` alone is
    /// the empty text.
    pub fn param(&self, name: &str) -> Option<&str> {
        let found = self.query.iter().find(|(k, _)| k == name);
        found.map(|(_, v)| v.as_str())
    }

    /// Query parameter `name` as a whole number. `None` if it is absent
    /// **or** not a number: ask [`Self::param`] if the two must differ.
    pub fn number(&self, name: &str) -> Option<u64> {
        self.param(name)?.parse().ok()
    }
}

/// Why a request was not accepted, with the status that says so.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Refusal {
    /// The status code of the answer.
    pub status: u16,
    /// What was wrong.
    pub message: String,
}

impl From<io::Error> for Refusal {
    fn from(e: io::Error) -> Self {
        match e.kind() {
            // Which of the two a read timeout gives depends on the system.
            io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut => {
                refuse(408, "the request took too long to arrive")
            }
            _ => refuse(400, &e.to_string()),
        }
    }
}

fn refuse(status: u16, message: &str) -> Refusal {
    Refusal {
        status,
        message: message.into(),
    }
}

/// Read one line of the head. A head that is cut short or passes its limit
/// is an error, never a shorter head.
fn head_line(head: &mut io::Take<impl BufRead>) -> Result<String, Refusal> {
    let mut line = String::new();
    head.read_line(&mut line)?;
    if line.ends_with('\n') {
        return Ok(line);
    }
    Err(match head.limit() {
        0 => refuse(431, "request head too large"),
        _ => refuse(400, "request head cut short"),
    })
}

/// The length of the body: one `Content-Length` of digits, or none.
fn body_length(headers: &Headers) -> Result<u64, Refusal> {
    if header(headers, "transfer-encoding").is_some() {
        return Err(refuse(411, "send a content-length, not transfer-encoding"));
    }
    let mut lengths = headers.iter().filter(|(k, _)| k == "content-length");
    let Some((_, len)) = lengths.next() else {
        return Ok(0);
    };
    let digits = !len.is_empty() && len.bytes().all(|b| b.is_ascii_digit());
    if !digits || lengths.next().is_some() {
        return Err(refuse(400, "bad content-length"));
    }
    // Digits that do not parse are a number beyond 64 bits: too large.
    let len = len.parse().unwrap_or(u64::MAX);
    if len > MAX_BODY_BYTES {
        return Err(refuse(413, "body too large"));
    }
    Ok(len)
}

/// Read one request.
pub fn read_request(stream: impl Read) -> Result<Request, Refusal> {
    let mut reader = BufReader::new(stream);
    // The limit covers the head only; the body has its own.
    let mut head = reader.by_ref().take(MAX_HEAD_BYTES);
    let line = head_line(&mut head)?;
    let words: Vec<&str> = line.split_whitespace().collect();
    let [method, target, "HTTP/1.1" | "HTTP/1.0"] = words[..] else {
        return Err(refuse(400, "malformed request line"));
    };
    let (path, query) = target.split_once('?').unwrap_or((target, ""));
    let mut req = Request {
        method: method.into(),
        path: path.into(),
        query: query
            .split('&')
            .map(|p| p.split_once('=').unwrap_or((p, "")))
            .map(|(k, v)| (k.into(), v.into()))
            .collect(),
        headers: Vec::new(),
        body: Vec::new(),
    };
    loop {
        let line = head_line(&mut head)?;
        if line == "\r\n" || line == "\n" {
            break;
        }
        // A name with a space in or before it is not a header: two programs
        // could read such a line in two ways.
        let (name, value) = line
            .split_once(':')
            .filter(|(k, _)| !k.is_empty() && !k.contains(char::is_whitespace))
            .ok_or_else(|| refuse(400, "malformed header"))?;
        req.headers
            .push((name.to_ascii_lowercase(), value.trim().into()));
    }
    let len = body_length(&req.headers)?;
    // The buffer grows with what arrives, not with what was announced.
    reader.take(len).read_to_end(&mut req.body)?;
    if req.body.len() as u64 != len {
        return Err(refuse(400, "body cut short"));
    }
    Ok(req)
}

/// A response.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Response {
    /// Status code.
    pub status: u16,
    /// Headers besides `Content-Length` and `Connection`.
    pub headers: Headers,
    /// The body.
    pub body: String,
}

impl Response {
    /// A response with this content type.
    pub fn new(status: u16, content_type: &str, body: String) -> Self {
        Response {
            status,
            headers: vec![("content-type".into(), content_type.into())],
            body,
        }
    }

    /// A JSON response.
    pub fn json(status: u16, body: String) -> Self {
        Self::new(status, "application/json", body)
    }

    /// `{"error": message}`.
    pub fn error(status: u16, message: &str) -> Self {
        Self::json(status, format!("{{\"error\":{}}}", json_string(message)))
    }

    /// Add a header.
    pub fn with(mut self, name: &str, value: &str) -> Self {
        self.headers.push((name.into(), value.into()));
        self
    }
}

/// The reason phrase of the status codes this service uses.
pub fn reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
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

/// The bytes of `resp` on the wire.
fn encode(resp: &Response) -> Vec<u8> {
    let mut out = format!("HTTP/1.1 {} {}\r\n", resp.status, reason(resp.status));
    for (k, v) in &resp.headers {
        out += &format!("{k}: {v}\r\n");
    }
    out += &format!(
        "content-length: {}\r\nconnection: close\r\n\r\n{}",
        resp.body.len(),
        resp.body
    );
    out.into_bytes()
}

/// `s` as a JSON string literal.
pub fn json_string(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars() {
        match c {
            '"' | '\\' => out.extend(['\\', c]),
            c if u32::from(c) < 0x20 => out += &format!("\\u{:04x}", u32::from(c)),
            c => out.push(c),
        }
    }
    out + "\""
}

/// A request handler, called on the connection's own thread.
pub type Handler = Arc<dyn Fn(&Request) -> Response + Send + Sync>;

/// A socket with one deadline for everything read from or written to it.
struct Timed<'a> {
    stream: &'a TcpStream,
    until: Instant,
}

impl<'a> Timed<'a> {
    fn new(stream: &'a TcpStream, time: Duration) -> Self {
        Timed {
            stream,
            until: Instant::now() + time,
        }
    }

    fn left(&self) -> io::Result<Option<Duration>> {
        let left = self.until.saturating_duration_since(Instant::now());
        match left.is_zero() {
            true => Err(io::ErrorKind::TimedOut.into()),
            false => Ok(Some(left)),
        }
    }

    /// Like `write_all`, which would give every single write its own time.
    fn send(&mut self, resp: &Response) -> io::Result<()> {
        let bytes = encode(resp);
        let mut sent = 0;
        while sent < bytes.len() {
            self.stream.set_write_timeout(self.left()?)?;
            sent += self.stream.write(&bytes[sent..])?;
        }
        Ok(())
    }
}

impl Read for Timed<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.stream.set_read_timeout(self.left()?)?;
        self.stream.read(buf)
    }
}

/// Answer the one request of a connection.
fn serve(stream: &TcpStream, handler: &Handler, time: Duration) {
    let request = read_request(Timed::new(stream, time));
    let resp = match &request {
        // The panic itself is reported on standard error by Rust.
        Ok(req) => catch_unwind(AssertUnwindSafe(|| handler(req)))
            .unwrap_or_else(|_| Response::error(500, "internal error")),
        Err(e) => Response::error(e.status, &e.message),
    };
    let mut client = Timed::new(stream, time);
    if client.send(&resp).is_ok() && request.is_err() {
        // Closing a socket with unread bytes can destroy the answer on its
        // way. So say that it is complete, and read a refused request away.
        let _ = stream.shutdown(Shutdown::Write);
        let _ = io::copy(&mut client.take(8 * MAX_BODY_BYTES), &mut io::sink());
    }
}

/// A place among the open connections, given back when it is dropped,
/// however the connection's thread ends.
struct Place(Arc<AtomicUsize>);

impl Place {
    fn take(open: &Arc<AtomicUsize>, limit: usize) -> Option<Place> {
        let place = Place(open.clone());
        // Only the accept thread takes places, so nobody comes in between.
        let before = open.fetch_add(1, Ordering::SeqCst);
        (before < limit).then_some(place)
    }
}

impl Drop for Place {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// The accept loop: one thread for each connection from `incoming`, up to
/// the limit, until `stop` is set.
fn accept_all(
    incoming: impl Iterator<Item = io::Result<TcpStream>>,
    handler: &Handler,
    limits: Limits,
    stop: &AtomicBool,
    open: &Arc<AtomicUsize>,
) {
    for stream in incoming {
        if stop.load(Ordering::SeqCst) {
            break;
        }
        let Ok(stream) = stream else {
            // No file descriptor is free, for example. The next try would
            // fail as well, at once: wait a moment.
            thread::sleep(ACCEPT_PAUSE);
            continue;
        };
        let Some(place) = Place::take(open, limits.connections) else {
            // A short answer fits the empty send buffer, so a slow client
            // cannot stop this thread.
            let busy = Response::error(503, "too many connections");
            let _ = Timed::new(&stream, limits.time).send(&busy);
            continue;
        };
        let handler = handler.clone();
        let connection = move || {
            serve(&stream, &handler, limits.time);
            drop(stream);
            drop(place);
        };
        // `thread::spawn` would panic if the system has no thread left, and
        // end this loop for good. Here that closes one connection, and the
        // next one is tried again.
        let thread = thread::Builder::new().stack_size(limits.stack_bytes);
        let _ = thread.spawn(connection);
    }
}

/// A running server: one accept thread, and one thread per connection up to
/// [`Limits::connections`]. Dropping it stops accepting.
pub struct Server {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    open: Arc<AtomicUsize>,
    accept: Option<JoinHandle<()>>,
}

impl Server {
    /// Serve `handler` on `addr` (`127.0.0.1:0` picks a free port).
    pub fn start(addr: &str, handler: Handler) -> io::Result<Server> {
        Self::start_with(addr, handler, Limits::default())
    }

    /// [`Self::start`] with other limits.
    pub fn start_with(addr: &str, handler: Handler, limits: Limits) -> io::Result<Server> {
        let listener = TcpListener::bind(addr)?;
        let addr = listener.local_addr()?;
        let stop = Arc::new(AtomicBool::new(false));
        let open = Arc::new(AtomicUsize::new(0));
        let (stopped, places) = (stop.clone(), open.clone());
        let accept = thread::spawn(move || {
            accept_all(listener.incoming(), &handler, limits, &stopped, &places);
        });
        Ok(Server {
            addr,
            stop,
            open,
            accept: Some(accept),
        })
    }

    /// The address it listens on.
    pub fn addr(&self) -> SocketAddr {
        self.addr
    }

    /// Connections open now.
    pub fn open_connections(&self) -> usize {
        self.open.load(Ordering::SeqCst)
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        // `accept` blocks; one connection wakes it so that it sees the flag.
        let _ = TcpStream::connect(self.addr);
        if let Some(t) = self.accept.take() {
            let _ = t.join();
        }
    }
}

/// Send one request and return `(status, headers, body)`.
pub fn send(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
) -> io::Result<(u16, Headers, String)> {
    let mut s = TcpStream::connect(addr)?;
    s.set_read_timeout(Some(Duration::from_secs(20)))?;
    let mut req = format!("{method} {target} HTTP/1.1\r\nhost: {addr}\r\n");
    for (k, v) in headers {
        req += &format!("{k}: {v}\r\n");
    }
    req += &format!("content-length: {}\r\n\r\n{body}", body.len());
    s.write_all(req.as_bytes())?;
    let mut raw = String::new();
    s.read_to_string(&mut raw)?;
    parse_reply(&raw).ok_or_else(|| io::Error::other("malformed response"))
}

fn parse_reply(raw: &str) -> Option<(u16, Headers, String)> {
    let (head, body) = raw.split_once("\r\n\r\n")?;
    let mut lines = head.split("\r\n");
    let status = lines.next()?.split(' ').nth(1)?.parse().ok()?;
    let headers = lines
        .filter_map(|l| l.split_once(": "))
        .map(|(k, v)| (k.into(), v.into()))
        .collect();
    Some((status, headers, body.into()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_line_headers_query_and_body() {
        let raw = b"PUT /items/7?cost_us=5&flag&x=y HTTP/1.1\r\nHost: a\r\nContent-Length: 5\r\n\r\nhello";
        let r = read_request(&raw[..]).unwrap();
        assert_eq!((r.method.as_str(), r.path.as_str()), ("PUT", "/items/7"));
        assert_eq!((r.number("cost_us"), r.number("x")), (Some(5), None));
        assert_eq!((r.number("none"), r.param("none")), (None, None));
        assert_eq!((r.param("x"), r.param("flag")), (Some("y"), Some("")));
        assert_eq!(header(&r.headers, "host"), Some("a"));
        assert_eq!(r.body, b"hello");
        let r = read_request(&b"GET / HTTP/1.0\n\n"[..]).unwrap();
        assert_eq!((r.headers.len(), r.body.len()), (0, 0));
    }

    #[test]
    fn rejects_malformed_requests() {
        let long = format!("GET / HTTP/1.1\r\nx: {}\r\n\r\n", "a".repeat(20_000));
        let endless = "a".repeat(20_000);
        let with = |headers: &str| format!("PUT / HTTP/1.1\r\n{headers}\r\n\r\nhi");
        for (raw, status, why) in [
            ("NONSENSE\r\n\r\n", 400, "malformed request line"),
            ("GET / HTTP/2\r\n\r\n", 400, "malformed request line"),
            ("", 400, "head cut short"),
            ("GET / HTTP/1.1\r\nHost: a\r\n", 400, "head cut short"),
            ("GET / HTTP/1.1\r\nHost: a", 400, "head cut short"),
            (&long, 431, "head too large"),
            (&endless, 431, "head too large"),
            (&with("no colon"), 400, "malformed header"),
            (&with("Host : a"), 400, "malformed header"),
            (&with("Host: a\r\n folded: b"), 400, "malformed header"),
            (&with(": a"), 400, "malformed header"),
            (&with("Content-Length: x"), 400, "bad content-length"),
            (&with("Content-Length: -1"), 400, "bad content-length"),
            (&with("Content-Length: +2"), 400, "bad content-length"),
            (&with("Content-Length:"), 400, "bad content-length"),
            (
                &with("Content-Length: 2\r\nContent-Length: 1"),
                400,
                "bad content-length",
            ),
            (&with("Content-Length: 5"), 400, "body cut short"),
            (&with("Content-Length: 1048577"), 413, "body too large"),
            (
                &with("Content-Length: 99999999999999999999"),
                413,
                "body too large",
            ),
            (&with("Transfer-Encoding: chunked"), 411, "content-length"),
        ] {
            let e = read_request(raw.as_bytes()).unwrap_err();
            assert!(e.message.contains(why), "{raw:.40}: {e:?}");
            assert_eq!(e.status, status, "{raw:.40}");
        }
        assert_eq!(
            read_request(&b"GET / HTTP/1.1\r\n\xff\r\n\r\n"[..])
                .unwrap_err()
                .status,
            400
        );
    }

    #[test]
    fn serves_until_dropped_and_answers_garbage_with_400() {
        let handler: Handler = Arc::new(|r| Response::json(200, json_string(&r.path)));
        let server = Server::start("127.0.0.1:0", handler).unwrap();
        let addr = server.addr();
        let (status, headers, body) = send(addr, "GET", "/a", &[("x-a", "1")], "").unwrap();
        assert_eq!((status, body.as_str()), (200, "\"/a\""));
        assert_eq!(header(&headers, "content-type"), Some("application/json"));
        let (status, _, _) = send(addr, "TWO WORDS", "/", &[], "").unwrap();
        assert_eq!(status, 400);
        drop(server);
        assert!(send(addr, "GET", "/a", &[], "").is_err());
    }

    /// Without the pause a server with no free file descriptor tries again
    /// at once, for ever, and keeps a processor busy.
    #[test]
    fn an_accept_error_is_waited_out_and_the_loop_goes_on() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let handler: Handler = Arc::new(|_| Response::json(200, "{}".into()));
        let failed = || Err(io::Error::other("no file descriptor is free"));
        let started = Instant::now();
        thread::scope(|scope| {
            let client = scope.spawn(move || send(addr, "GET", "/", &[], "").unwrap().0);
            let incoming = [failed(), failed()].into_iter();
            let incoming = incoming.chain(listener.incoming().take(1));
            let (stop, open) = (AtomicBool::new(false), Arc::default());
            accept_all(incoming, &handler, Limits::default(), &stop, &open);
            assert_eq!(client.join().unwrap(), 200);
        });
        assert!(started.elapsed() >= 2 * ACCEPT_PAUSE);
    }

    #[test]
    fn no_time_left_is_a_408() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let client = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let late = read_request(Timed::new(&client, Duration::ZERO)).unwrap_err();
        assert_eq!(late.status, 408);
    }

    #[test]
    fn json_escapes_and_status_lines() {
        assert_eq!(json_string("a\"b\\c\n"), "\"a\\\"b\\\\c\\u000a\"");
        let e = Response::error(400, "no \"id\"").with("allow", "GET");
        assert_eq!(e.body, "{\"error\":\"no \\\"id\\\"\"}");
        assert_eq!(header(&e.headers, "allow"), Some("GET"));
        let known = [200, 400, 404, 405, 408, 409, 411, 413, 431, 500, 503].map(reason);
        assert!(!known.contains(&"Unknown") && reason(999) == "Unknown");
        assert_eq!(parse_reply("nonsense"), None);
    }
}
