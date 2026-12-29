//! A deliberately small HTTP/1.1 layer on `std::net`, enough for a JSON
//! service and its tests: one request per connection, `Content-Length`
//! bodies, no chunked encoding (a request that uses it gets `411`), no
//! keep-alive, no TLS.
//!
//! What a stranger can send is limited, because the inbound side of a
//! sidecar is open to the network: 16 KiB of head and 1 MiB of body, counted
//! while they are read; 10 s for the whole request to arrive (not per read,
//! or one byte every few seconds would hold a thread for hours); at most
//! [`MAX_CONNECTIONS`] connections at once, `503` above that. A handler that
//! panics costs its own request a `500` and nothing else.
//!
//! A production service would use a real server (hyper, axum, actix); the
//! point here is to stay on the standard library and keep every byte on the
//! wire visible.
//!
//! (Grown from the bulkhead lesson's copy; the request keeps its raw target
//! so a proxy can forward it unchanged, and the address it came from; bodies
//! are bytes in both directions; and [`exchange`] is the upstream client a
//! proxy needs: one deadline for connect, write and the whole answer, and an
//! answer that ends too early is an error, not a short answer.)
//!
//! Author: Animesh Kumar Dubey

use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{IpAddr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

/// Largest request head (request line + headers) accepted.
pub const MAX_HEAD_BYTES: usize = 16 * 1024;
/// Largest request body accepted.
pub const MAX_BODY_BYTES: usize = 1024 * 1024;
/// Largest answer (head and body) read from an upstream.
pub const MAX_REPLY_BYTES: usize = 8 * 1024 * 1024;
/// Time for a whole request to arrive, and for an answer to be taken.
pub const REQUEST_TIMEOUT: Duration = Duration::from_secs(10);
/// Connections one server works on at a time (one thread each).
pub const MAX_CONNECTIONS: usize = 256;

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
    /// The address the connection came from (`None` if it is not known).
    pub peer: Option<IpAddr>,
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

    /// True if the caller is on this machine: in a pod, the containers share
    /// one network namespace, so the app reaches its sidecar on loopback and
    /// nobody outside the pod can.
    pub fn is_local(&self) -> bool {
        self.peer.is_some_and(|ip| ip.to_canonical().is_loopback())
    }
}

/// Why a request could not be read: the status to answer, and the reason.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Rejected {
    /// `400`, `408`, `411`, `413` or `431`.
    pub status: u16,
    /// For the error body.
    pub message: &'static str,
}

fn reject(status: u16, message: &'static str) -> Rejected {
    Rejected { status, message }
}

fn bad(message: &'static str) -> Rejected {
    reject(400, message)
}

/// A read that failed: too slow is `408`, anything else `400`.
fn read_failed(e: &io::Error) -> Rejected {
    match classify(e) {
        SendError::Timeout => reject(408, "the request took too long to arrive"),
        _ => bad("the request ended early"),
    }
}

/// The time left until `deadline`, or a timeout error.
fn left(deadline: Instant) -> io::Result<Duration> {
    let rest = deadline.saturating_duration_since(Instant::now());
    if rest.is_zero() {
        return Err(io::ErrorKind::TimedOut.into());
    }
    Ok(rest)
}

/// Reads from a socket until one deadline for all reads together.
struct Until<'a> {
    stream: &'a TcpStream,
    deadline: Instant,
}

impl Read for Until<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.stream.set_read_timeout(Some(left(self.deadline)?))?;
        self.stream.read(buf)
    }
}

/// Write all of `data` before `deadline`.
fn write_until(mut stream: &TcpStream, mut data: &[u8], deadline: Instant) -> io::Result<()> {
    while !data.is_empty() {
        stream.set_write_timeout(Some(left(deadline)?))?;
        match stream.write(data) {
            Ok(0) => return Err(io::ErrorKind::WriteZero.into()),
            Ok(n) => data = &data[n..],
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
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

/// One line of the head, without its line end. `left` is what the head may
/// still take: a peer that never sends a newline is stopped there.
fn head_line(reader: &mut impl BufRead, left: &mut usize) -> Result<String, Rejected> {
    let mut line = Vec::new();
    let n = reader
        .take(*left as u64 + 1)
        .read_until(b'\n', &mut line)
        .map_err(|e| read_failed(&e))?;
    if n > *left {
        return Err(reject(431, "request head too large"));
    }
    *left -= n;
    if line.pop() != Some(b'\n') {
        return Err(bad("the request ended early"));
    }
    if line.last() == Some(&b'\r') {
        line.pop();
    }
    // A control character (a lone CR above all) could be read as a line end
    // by the next server and start a header this one never checked.
    if line.iter().any(|&c| (c < 0x20 && c != b'\t') || c == 0x7f) {
        return Err(bad("control character in the request head"));
    }
    String::from_utf8(line).map_err(|_| bad("the request head is not UTF-8"))
}

/// The one value of `Content-Length`: `None` if there is no such header, an
/// error if there are two or it is not a plain number.
fn content_length(headers: &[(String, String)]) -> Result<Option<usize>, &'static str> {
    let mut all = headers.iter().filter(|(k, _)| k == "content-length");
    let Some((_, v)) = all.next() else {
        return Ok(None);
    };
    if all.next().is_some() || v.is_empty() || !v.bytes().all(|b| b.is_ascii_digit()) {
        return Err("bad content-length");
    }
    // Digits only, so the one way to fail is a number that does not fit.
    Ok(Some(v.parse().unwrap_or(usize::MAX)))
}

/// Read one request from `stream`; all of it must arrive within `timeout`.
pub fn read_request(stream: &TcpStream, timeout: Duration) -> Result<Request, Rejected> {
    let peer = stream.peer_addr().ok().map(|a| a.ip());
    let mut reader = BufReader::new(Until {
        stream,
        deadline: Instant::now() + timeout,
    });
    let mut head_left = MAX_HEAD_BYTES;
    let line = head_line(&mut reader, &mut head_left)?;
    let mut parts = line.split(' ').filter(|p| !p.is_empty());
    let (method, target) = match (parts.next(), parts.next(), parts.next(), parts.next()) {
        (Some(m), Some(t), Some(v), None) if v.starts_with("HTTP/1.") => {
            (m.to_string(), t.to_string())
        }
        _ => return Err(bad("malformed request line")),
    };
    let mut headers = Vec::new();
    loop {
        let line = head_line(&mut reader, &mut head_left)?;
        if line.is_empty() {
            break;
        }
        let (k, v) = line.split_once(':').ok_or(bad("malformed header"))?;
        if k.is_empty() || k.contains([' ', '\t']) {
            return Err(bad("malformed header name"));
        }
        headers.push((k.to_ascii_lowercase(), v.trim().to_string()));
    }
    if headers.iter().any(|(k, _)| k == "transfer-encoding") {
        return Err(reject(
            411,
            "transfer-encoding is not supported: send content-length",
        ));
    }
    let len = content_length(&headers).map_err(bad)?.unwrap_or(0);
    if len > MAX_BODY_BYTES {
        return Err(reject(413, "body too large"));
    }
    let mut body = vec![0; len];
    reader.read_exact(&mut body).map_err(|e| read_failed(&e))?;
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
        peer,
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
    pub body: Vec<u8>,
}

impl Response {
    /// A JSON response.
    pub fn json(status: u16, body: String) -> Self {
        Self::bytes(status, body.into_bytes())
    }

    /// A response with any body, passed on byte for byte (what a proxy needs).
    pub fn bytes(status: u16, body: Vec<u8>) -> Self {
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
            body: body.into_bytes(),
        }
    }

    /// The body as text (for logs and tests).
    pub fn body_text(&self) -> String {
        String::from_utf8_lossy(&self.body).into_owned()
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
        408 => "Request Timeout",
        409 => "Conflict",
        411 => "Length Required",
        413 => "Content Too Large",
        431 => "Request Header Fields Too Large",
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
        // Framing is ours: a forwarded length or connection header would
        // contradict the body we actually send.
        if k.eq_ignore_ascii_case("content-length") || k.eq_ignore_ascii_case("connection") {
            continue;
        }
        out.push_str(&format!("{k}: {v}\r\n"));
    }
    out.push_str("\r\n");
    let mut out = out.into_bytes();
    out.extend_from_slice(&resp.body);
    write_until(stream, &out, Instant::now() + REQUEST_TIMEOUT)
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
    open: Arc<AtomicUsize>,
    accept: Option<JoinHandle<()>>,
}

/// One connection's place under the limit, given back however it ends.
struct Slot(Arc<AtomicUsize>);

impl Slot {
    fn take(open: &Arc<AtomicUsize>, max: usize) -> Option<Slot> {
        // Counted first, so that a refused one is given back by its drop.
        let before = open.fetch_add(1, Ordering::SeqCst);
        let slot = Slot(open.clone());
        (before < max).then_some(slot)
    }
}

impl Drop for Slot {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Read one request, answer it, close.
fn serve(stream: TcpStream, handler: &Handler, timeout: Duration) {
    let _ = stream.set_nodelay(true);
    match read_request(&stream, timeout) {
        Ok(req) => {
            let resp = catch_unwind(AssertUnwindSafe(|| handler(&req))).unwrap_or_else(|_| {
                eprintln!("handler panicked on {} {}", req.method, req.path);
                Response::error(500, "internal error")
            });
            let _ = write_response(&stream, &resp);
        }
        Err(r) => {
            let _ = write_response(&stream, &Response::error(r.status, r.message));
            // Closing with unread bytes resets the connection, and a reset
            // can overtake the answer. Take what is still coming, a little
            // and for a short time.
            let _ = stream.shutdown(Shutdown::Write);
            let rest = Until {
                stream: &stream,
                deadline: Instant::now() + Duration::from_secs(1),
            };
            let _ = io::copy(&mut rest.take(MAX_BODY_BYTES as u64), &mut io::sink());
        }
    }
}

impl Server {
    /// Bind `addr` (use `127.0.0.1:0` for an OS-chosen port) and serve every
    /// request with `handler`.
    pub fn start(addr: &str, handler: Handler) -> io::Result<Server> {
        Self::start_with(addr, handler, MAX_CONNECTIONS, REQUEST_TIMEOUT)
    }

    /// [`Server::start`] with other limits: connections at a time, and the
    /// time a whole request may take to arrive.
    pub fn start_with(
        addr: &str,
        handler: Handler,
        max_connections: usize,
        timeout: Duration,
    ) -> io::Result<Server> {
        let listener = TcpListener::bind(addr)?;
        let addr = listener.local_addr()?;
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        let open = Arc::new(AtomicUsize::new(0));
        let slots = open.clone();
        let accept = thread::spawn(move || {
            for conn in listener.incoming() {
                if flag.load(Ordering::SeqCst) {
                    break;
                }
                let Ok(stream) = conn else {
                    // Out of file descriptors, for example: wait, go on.
                    thread::sleep(Duration::from_millis(20));
                    continue;
                };
                let Some(slot) = Slot::take(&slots, max_connections) else {
                    let _ = write_response(&stream, &Response::error(503, "too many connections"));
                    continue;
                };
                let handler = handler.clone();
                // If no thread can be started, the closure is dropped, and
                // with it the connection and its slot; the loop goes on.
                let _ = thread::Builder::new().spawn(move || {
                    let _slot = slot;
                    serve(stream, &handler, timeout);
                });
            }
        });
        Ok(Server {
            addr,
            stop,
            open,
            accept: Some(accept),
        })
    }

    /// The address the server listens on.
    pub fn local_addr(&self) -> SocketAddr {
        self.addr
    }

    /// Wait until no connection is being served, at most `max`: before a
    /// process exits, the last answers must be written. True if none is left.
    pub fn wait_idle(&self, max: Duration) -> bool {
        let deadline = Instant::now() + max;
        while self.open.load(Ordering::SeqCst) > 0 {
            if Instant::now() >= deadline {
                return false;
            }
            thread::sleep(Duration::from_millis(5));
        }
        true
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

/// What [`exchange`] returns: the same with the body as bytes.
pub type RawReply = (u16, Vec<(String, String)>, Vec<u8>);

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
    /// Connected, but the answer was not valid HTTP, ended too early, was too
    /// large, or the peer reset.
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

/// For tests: an address where nobody answers. Port 1 is never handed out by
/// port 0, so no other program can get it by chance. (A port that is bound
/// and dropped again can belong to somebody else a moment later.)
#[cfg(test)]
pub(crate) fn nobody_there() -> SocketAddr {
    SocketAddr::from(([127, 0, 0, 1], 1))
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

/// [`exchange`] for text bodies (the demo apps and the tests).
pub fn send_with_deadline(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
    timeout: Duration,
) -> Result<Reply, SendError> {
    exchange(addr, method, target, headers, body.as_bytes(), timeout)
        .map(|(s, h, b)| (s, h, String::from_utf8_lossy(&b).into_owned()))
}

/// Send one request with a single deadline for connect, write and the whole
/// answer (not per read: a peer that drips one byte at a time still ends at
/// the deadline). This is the upstream client of the sidecar. An answer
/// shorter than its `Content-Length` is a [`SendError::Protocol`]: passing
/// half a body on as a whole one would hide that the upstream died.
pub fn exchange(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &[u8],
    timeout: Duration,
) -> Result<RawReply, SendError> {
    let timeout = timeout.max(Duration::from_millis(1));
    let deadline = Instant::now() + timeout;
    let s = TcpStream::connect_timeout(&addr, timeout).map_err(|_| SendError::Connect)?;
    let _ = s.set_nodelay(true);
    let mut req = format!(
        "{method} {target} HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\nContent-Length: {}\r\n",
        body.len()
    );
    for (k, v) in headers {
        req.push_str(&format!("{k}: {v}\r\n"));
    }
    req.push_str("\r\n");
    let mut req = req.into_bytes();
    req.extend_from_slice(body);
    write_until(&s, &req, deadline).map_err(|e| classify(&e))?;
    read_reply(
        Until {
            stream: &s,
            deadline,
        },
        method,
    )
}

/// The status and headers of an answer's head (without its blank line).
fn parse_reply_head(head: &[u8]) -> Option<(u16, Vec<(String, String)>)> {
    let head = String::from_utf8_lossy(head);
    let mut lines = head.split("\r\n");
    let mut first = lines.next()?.split(' ');
    first.next().filter(|v| v.starts_with("HTTP/1."))?;
    let status = first
        .next()?
        .parse()
        .ok()
        .filter(|s| (100..600).contains(s))?;
    let mut headers = Vec::new();
    for l in lines {
        // A lone CR or LF would start a new line in the answer we write.
        if l.contains(['\r', '\n']) {
            return None;
        }
        let (k, v) = l.split_once(':')?;
        headers.push((k.trim().to_ascii_lowercase(), v.trim().to_string()));
    }
    Some((status, headers))
}

fn read_reply(mut from: impl Read, method: &str) -> Result<RawReply, SendError> {
    let mut raw = Vec::new();
    let mut buf = [0u8; 8192];
    // The head, and how much body it announces, once it is here.
    let mut head: Option<(u16, Vec<(String, String)>)> = None;
    let mut want: Option<usize> = None;
    loop {
        if head.is_none() {
            if let Some(end) = raw.windows(4).position(|w| w == b"\r\n\r\n") {
                let (status, headers) = parse_reply_head(&raw[..end]).ok_or(SendError::Protocol)?;
                raw.drain(..end + 4);
                if status < 200 {
                    continue; // 100 Continue: the real answer follows
                }
                if headers.iter().any(|(k, _)| k == "transfer-encoding") {
                    return Err(SendError::Protocol); // not supported here
                }
                want = if method == "HEAD" || status == 204 || status == 304 {
                    Some(0)
                } else {
                    content_length(&headers).map_err(|_| SendError::Protocol)?
                };
                head = Some((status, headers));
            } else if raw.len() > 4 * MAX_HEAD_BYTES {
                return Err(SendError::Protocol);
            }
        }
        if want.unwrap_or(0).max(raw.len()) > MAX_REPLY_BYTES {
            return Err(SendError::Protocol);
        }
        let complete = want.is_some_and(|n| raw.len() >= n);
        let n = if complete {
            0
        } else {
            match from.read(&mut buf) {
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                r => r.map_err(|e| classify(&e))?,
            }
        };
        if n > 0 {
            raw.extend_from_slice(&buf[..n]);
            continue;
        }
        // Complete, or the peer closed: without a length that is the end of
        // the body, with one (or before the head was over) it came too early.
        return match (head, want) {
            (Some(_), Some(n)) if raw.len() < n => Err(SendError::Protocol),
            (Some((status, headers)), want) => {
                raw.truncate(want.unwrap_or(raw.len()));
                Ok((status, headers, raw))
            }
            (None, _) => Err(SendError::Protocol),
        };
    }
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

    fn round_trip(raw: &'static [u8]) -> Result<Request, Rejected> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            s.write_all(raw).unwrap();
            s.shutdown(Shutdown::Write).unwrap();
        });
        let (stream, _) = listener.accept().unwrap();
        let r = read_request(&stream, REQUEST_TIMEOUT);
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
        assert!(r.is_local() && r.peer == Some(IpAddr::from([127, 0, 0, 1])));
    }

    #[test]
    fn only_loopback_counts_as_local() {
        let mut r = round_trip(b"GET / HTTP/1.1\r\n\r\n").unwrap();
        for (ip, local) in [
            (Some("127.0.0.1"), true),
            (Some("::1"), true),
            (Some("::ffff:127.0.0.1"), true),
            (Some("10.0.0.7"), false),
            (Some("::ffff:10.0.0.7"), false),
            (None, false),
        ] {
            r.peer = ip.map(|s| s.parse().unwrap());
            assert_eq!(r.is_local(), local, "{ip:?}");
        }
    }

    #[test]
    fn requests_that_break_the_framing_are_refused_with_the_right_status() {
        for (raw, status) in [
            (
                &b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n"[..],
                411,
            ),
            (
                b"POST / HTTP/1.1\r\nContent-Length: 5\r\nContent-Length: 5\r\n\r\nhello",
                400,
            ),
            (b"POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n", 400),
            (b"POST / HTTP/1.1\r\nContent-Length: +5\r\n\r\nhello", 400),
            (
                b"POST / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n",
                413,
            ),
            (b"POST / HTTP/1.1\r\nContent-Length: 9\r\n\r\nshort", 400),
            (b"GET / HTTP/1.1\r\nX-Mesh-Peer : admin\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nX-A: 1\rX-Mesh-Peer: admin\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nX-A: 1\r\n folded\r\n\r\n", 400),
            (b"GET / HTTP/1.1 more\r\n\r\n", 400),
            (b"GET / HTTP/1.1\r\nX-A: \xff\r\n\r\n", 400),
        ] {
            let got = round_trip(raw).map_err(|r| r.status).err();
            assert_eq!(got, Some(status), "{}", String::from_utf8_lossy(raw));
        }
    }

    fn status_of(mut s: &TcpStream) -> String {
        let mut out = Vec::new();
        let _ = s.read_to_end(&mut out);
        String::from_utf8_lossy(&out).chars().take(12).collect()
    }

    fn hello() -> Handler {
        Arc::new(|r: &Request| match r.path.as_str() {
            "/panic" => panic!("on purpose"),
            _ => Response::json(200, "{}".into()),
        })
    }

    #[test]
    fn a_head_without_a_newline_is_cut_off_at_the_limit() {
        let server = Server::start("127.0.0.1:0", hello()).unwrap();
        let mut s = TcpStream::connect(server.local_addr()).unwrap();
        s.write_all(&vec![b'a'; MAX_HEAD_BYTES + 1]).unwrap();
        // The answer comes although the line never ended.
        assert_eq!(status_of(&s), "HTTP/1.1 431");
        let mut s = TcpStream::connect(server.local_addr()).unwrap();
        let many = "X-A: 1\r\n".repeat(MAX_HEAD_BYTES / 8);
        s.write_all(format!("GET / HTTP/1.1\r\n{many}\r\n").as_bytes())
            .unwrap();
        assert_eq!(status_of(&s), "HTTP/1.1 431");
    }

    #[test]
    fn a_request_has_one_deadline_however_slowly_it_drips() {
        let server =
            Server::start_with("127.0.0.1:0", hello(), 4, Duration::from_millis(300)).unwrap();
        let s = TcpStream::connect(server.local_addr()).unwrap();
        let drip = s.try_clone().unwrap();
        // One byte at a time, each well inside the deadline, for ever.
        let t = thread::spawn(move || {
            while (&drip).write_all(b"a").is_ok() {
                thread::sleep(Duration::from_millis(20));
            }
        });
        assert_eq!(status_of(&s), "HTTP/1.1 408");
        t.join().unwrap();
    }

    #[test]
    fn connections_over_the_limit_get_503_and_a_panic_costs_one_request() {
        let server = Server::start_with("127.0.0.1:0", hello(), 1, REQUEST_TIMEOUT).unwrap();
        let addr = server.local_addr();
        // The accept thread takes connections in order, so this one has the
        // only slot when the next is accepted.
        assert!(server.wait_idle(Duration::ZERO));
        let held = TcpStream::connect(addr).unwrap();
        assert_eq!(
            status_of(&TcpStream::connect(addr).unwrap()),
            "HTTP/1.1 503"
        );
        assert!(!server.wait_idle(Duration::ZERO), "one is still open");
        (&held).write_all(b"GET /panic HTTP/1.1\r\n\r\n").unwrap();
        assert_eq!(status_of(&held), "HTTP/1.1 500");
        // The slot comes back once that thread is done.
        assert!(server.wait_idle(REQUEST_TIMEOUT));
        assert_eq!(send(addr, "GET", "/", &[], "").unwrap().0, 200);
    }

    #[test]
    fn answers_are_read_by_their_length_and_a_short_one_is_an_error() {
        let read = |raw: &[u8], method: &str| read_reply(raw, method).map(|r| (r.0, r.2));
        let ok = |s: u16, b: &[u8]| Ok((s, b.to_vec()));
        let bad = Err(SendError::Protocol);
        let r = |raw: &[u8]| read(raw, "GET");
        assert_eq!(
            r(b"HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\n\xff\x00\x80more"),
            ok(200, b"\xff\x00\x80")
        );
        assert_eq!(
            r(b"HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nhalf"),
            bad
        );
        assert_eq!(
            r(b"HTTP/1.1 200 OK\r\n\r\nto the end"),
            ok(200, b"to the end")
        );
        assert_eq!(
            r(b"HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 201 Created\r\nContent-Length: 0\r\n\r\n"),
            ok(201, b"")
        );
        assert_eq!(
            read(b"HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\n", "HEAD"),
            ok(200, b"")
        );
        for junk in [
            &b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n"[..],
            b"HTTP/1.1 9999 Odd\r\n\r\n",
            b"HTTP/1.1 200 OK\r\nX: a\nSet-Cookie: b\r\n\r\n",
            b"HTTP/1.1 200 OK\r\nContent-Length: 99999999999999\r\n\r\n",
            b"HTTP/1.1 200 OK\r\nX: cut",
        ] {
            assert_eq!(r(junk), bad, "{}", String::from_utf8_lossy(junk));
        }
        assert_eq!(r(&vec![b'a'; 5 * MAX_HEAD_BYTES]), bad, "endless head");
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
        // The port is free again and another program may take it at once, but
        // that one would not echo this path.
        let path = "/after-the-end";
        let echoed = send(addr, "GET", path, &[], "").is_ok_and(|r| r.2.contains(path));
        assert!(!echoed, "stopped server still answers");
    }

    #[test]
    fn deadline_client_classifies_failures() {
        assert_eq!(
            send_with_deadline(
                nobody_there(),
                "GET",
                "/",
                &[],
                "",
                Duration::from_millis(500)
            ),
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
        assert_eq!(percent_decode("a%2Fb%zz%+f%", false), "a/b%zz%+f%");
        assert_eq!(percent_decode("a+b", false), "a+b");
        assert_eq!(percent_decode("a+b%2B", true), "a b+");
    }

    #[test]
    fn json_escaping_and_responses() {
        assert_eq!(json_string("a\"b\\c\nd\u{1}"), "\"a\\\"b\\\\c\\nd\\u0001\"");
        let t = Response::text(200, "text/plain", "x".into());
        assert_eq!(t.headers[0].1, "text/plain");
        let r = Response::error(400, "bad \"count\"").with_header("Retry-After", "1");
        assert_eq!(r.body_text(), "{\"error\":\"bad \\\"count\\\"\"}");
        assert_eq!(r.headers[0].0, "Retry-After");
        for s in [
            200, 201, 204, 400, 401, 403, 404, 405, 408, 409, 411, 413, 429, 431, 500, 502, 503,
            504, 418,
        ] {
            assert!(!reason(s).is_empty());
        }
    }
}
