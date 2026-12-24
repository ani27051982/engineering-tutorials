//! A small HTTP/1.1 layer on `std::net`: one request per connection,
//! `Content-Length` bodies, no keep-alive, no TLS. Enough for this lesson's
//! service and its tests, with every byte on the wire visible.
//!
//! A shorter version of the one in the [multi-level cache](../multi-level-cache/)
//! lesson. A production service would use a real server.
//!
//! Author: Animesh Kumar Dubey

use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::Duration;

/// Largest request line plus headers accepted.
pub const MAX_HEAD_BYTES: u64 = 16 * 1024;
/// Largest request body accepted.
pub const MAX_BODY_BYTES: usize = 1024 * 1024;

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
    /// The integer value of query parameter `name`, if there is one.
    pub fn number(&self, name: &str) -> Option<u64> {
        let found = self.query.iter().find(|(k, _)| k == name);
        found.and_then(|(_, v)| v.parse().ok())
    }
}

fn bad(msg: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, msg)
}

/// Read one request.
pub fn read_request(stream: impl Read) -> io::Result<Request> {
    let mut reader = BufReader::new(stream);
    // The limit covers the head only; the body has its own.
    let mut head = reader.by_ref().take(MAX_HEAD_BYTES);
    let mut line = String::new();
    head.read_line(&mut line)?;
    let words: Vec<&str> = line.split_whitespace().collect();
    let [method, target, "HTTP/1.1" | "HTTP/1.0"] = words[..] else {
        return Err(bad("malformed request line"));
    };
    let (path, query) = target.split_once('?').unwrap_or((target, ""));
    let mut req = Request {
        method: method.into(),
        path: path.into(),
        query: query
            .split('&')
            .filter_map(|p| p.split_once('='))
            .map(|(k, v)| (k.into(), v.into()))
            .collect(),
        headers: Vec::new(),
        body: Vec::new(),
    };
    loop {
        let mut line = String::new();
        if head.read_line(&mut line)? == 0 {
            return Err(bad("request head too large or cut short"));
        }
        if line.trim_end().is_empty() {
            break;
        }
        let (k, v) = line
            .split_once(':')
            .ok_or_else(|| bad("malformed header"))?;
        let name = k.trim().to_ascii_lowercase();
        req.headers.push((name, v.trim().into()));
    }
    let len = header(&req.headers, "content-length").unwrap_or("0");
    let len: usize = len.parse().map_err(|_| bad("bad content-length"))?;
    if len > MAX_BODY_BYTES {
        return Err(bad("body too large"));
    }
    req.body = vec![0; len];
    reader.read_exact(&mut req.body)?;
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
        409 => "Conflict",
        _ => "Unknown",
    }
}

fn write_response(stream: &mut TcpStream, resp: &Response) -> io::Result<()> {
    let mut out = format!("HTTP/1.1 {} {}\r\n", resp.status, reason(resp.status));
    for (k, v) in &resp.headers {
        out += &format!("{k}: {v}\r\n");
    }
    out += &format!(
        "content-length: {}\r\nconnection: close\r\n\r\n{}",
        resp.body.len(),
        resp.body
    );
    stream.write_all(out.as_bytes())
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

/// A running server: one accept thread, one thread per connection. Dropping
/// it stops accepting.
pub struct Server {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    accept: Option<JoinHandle<()>>,
}

impl Server {
    /// Serve `handler` on `addr` (`127.0.0.1:0` picks a free port).
    pub fn start(addr: &str, handler: Handler) -> io::Result<Server> {
        let listener = TcpListener::bind(addr)?;
        let addr = listener.local_addr()?;
        let stop = Arc::new(AtomicBool::new(false));
        let stopped = stop.clone();
        let accept = thread::spawn(move || {
            for mut stream in listener.incoming().flatten() {
                if stopped.load(Ordering::SeqCst) {
                    break;
                }
                let handler = handler.clone();
                thread::spawn(move || {
                    // A silent client must not hold its thread for ever.
                    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
                    let resp = match read_request(&stream) {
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

    /// The address it listens on.
    pub fn addr(&self) -> SocketAddr {
        self.addr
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
    parse_reply(&raw).ok_or_else(|| bad("malformed response"))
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
        assert_eq!(r.number("none"), None);
        assert_eq!(header(&r.headers, "host"), Some("a"));
        assert_eq!(r.body, b"hello");
    }

    #[test]
    fn rejects_malformed_requests() {
        let long = format!("GET / HTTP/1.1\r\nx: {}\r\n\r\n", "a".repeat(20_000));
        for (raw, why) in [
            ("NONSENSE\r\n\r\n", "malformed request line"),
            ("GET / HTTP/2\r\n\r\n", "malformed request line"),
            ("GET / HTTP/1.1\r\nno colon\r\n\r\n", "malformed header"),
            (
                "GET / HTTP/1.1\r\nContent-Length: x\r\n\r\n",
                "bad content-length",
            ),
            (
                "GET / HTTP/1.1\r\nContent-Length: 9999999\r\n\r\n",
                "body too large",
            ),
            ("GET / HTTP/1.1\r\nHost: a\r\n", "too large or cut short"),
            (&long, "too large or cut short"),
            (
                "GET / HTTP/1.1\r\nContent-Length: 5\r\n\r\nhi",
                "fill whole buffer",
            ),
        ] {
            let e = read_request(raw.as_bytes()).unwrap_err().to_string();
            assert!(e.contains(why), "{raw:.40}: {e}");
        }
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

    #[test]
    fn json_escapes_and_status_lines() {
        assert_eq!(json_string("a\"b\\c\n"), "\"a\\\"b\\\\c\\u000a\"");
        let e = Response::error(400, "no \"id\"").with("allow", "GET");
        assert_eq!(e.body, "{\"error\":\"no \\\"id\\\"\"}");
        assert_eq!(header(&e.headers, "allow"), Some("GET"));
        let known = [200, 400, 404, 405, 409].map(reason);
        assert!(!known.contains(&"Unknown") && reason(999) == "Unknown");
        assert_eq!(parse_reply("nonsense"), None);
    }
}
