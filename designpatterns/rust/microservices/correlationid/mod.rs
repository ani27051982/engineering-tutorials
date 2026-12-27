//! # Correlation ID
//!
//! One id ties together everything a single request caused, in every
//! service. A [`CorrelationMiddleware`] wraps each service's handler. For
//! every incoming request it
//!
//! 1. reads `X-Correlation-ID` (header names are case-insensitive) and keeps
//!    it if it is valid, or makes a new one with the injected generator;
//! 2. stores it in a [`RequestContext`] handed to the handler;
//! 3. adds it to every log line the handler writes through that context;
//! 4. adds it to every downstream request made through that context; and
//! 5. echoes it in the response.
//!
//! An incoming id that is empty, longer than 64 characters or contains other
//! characters than `[A-Za-z0-9._-]` is replaced (and a WARN line says so):
//! copying attacker-controlled text into headers and logs invites header and
//! log injection.
//!
//! Log lines use the layout of the `logaggregation` lesson, so an aggregator
//! can parse them. Behaviour matches
//! `designpatterns/fixtures/regression/correlationid.json`.
//!
//! ```
//! use std::cell::RefCell;
//! use std::collections::BTreeMap;
//! use std::rc::Rc;
//! use designpatterns::microservices::correlationid::*;
//!
//! let lines = Rc::new(RefCell::new(Vec::new()));
//! let sink: Sink = { let lines = lines.clone(); Rc::new(move |s: &str, l: &str| lines.borrow_mut().push(format!("{s}|{l}"))) };
//! let clock: Clock = Rc::new(|| 1000);
//!
//! let pay = CorrelationMiddleware::new("payments", sequential_ids("pay-"), clock.clone(), sink.clone(), LogFormat::Kv)
//!     .wrap(|_req, ctx| {
//!         ctx.log("INFO", "payment captured", &BTreeMap::new()).unwrap();
//!         Response::new(200, "paid")
//!     });
//! let gw = CorrelationMiddleware::new("gateway", sequential_ids("gw-"), clock, sink, LogFormat::Kv)
//!     .wrap(move |_req, ctx| {
//!         ctx.log("INFO", "request received", &BTreeMap::new()).unwrap();
//!         ctx.call(&pay, &Request::new("POST", "/payments"))
//!     });
//!
//! let response = gw(&Request::new("GET", "/checkout"));
//! assert_eq!(response.header(CORRELATION_HEADER), Some("gw-1"));
//! assert_eq!(*lines.borrow(), vec![
//!     r#"gateway|ts=1000 level=INFO msg="request received" correlation_id=gw-1"#,
//!     r#"payments|ts=1000 level=INFO msg="payment captured" correlation_id=gw-1"#,
//! ]);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::collections::BTreeMap;
use std::fmt;
use std::rc::Rc;

/// The header that carries the id between services.
pub const CORRELATION_HEADER: &str = "X-Correlation-ID";

/// Bounds what a client can make every service log and echo.
const MAX_ID_LENGTH: usize = 64;

const LEVELS: [&str; 4] = ["DEBUG", "INFO", "WARN", "ERROR"];

/// 1 to 64 characters, each a letter, digit, `.`, `_` or `-`.
pub fn is_valid_correlation_id(value: &str) -> bool {
    // Byte length: any non-ASCII character is invalid anyway.
    (1..=MAX_ID_LENGTH).contains(&value.len())
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

/// Makes a new correlation id.
pub type IdGenerator = Rc<dyn Fn() -> String>;
/// Returns the current time in milliseconds.
pub type Clock = Rc<dyn Fn() -> u64>;
/// Receives `(service, line)` for every log line.
pub type Sink = Rc<dyn Fn(&str, &str)>;
/// A wrapped service: request in, response out.
pub type Handler = Rc<dyn Fn(&Request) -> Response>;

/// Deterministic generator: `prefix1`, `prefix2`, ... (use random UUIDs in
/// production).
pub fn sequential_ids(prefix: &str) -> IdGenerator {
    let prefix = prefix.to_string();
    let counter = Cell::new(0u64);
    Rc::new(move || {
        counter.set(counter.get() + 1);
        format!("{prefix}{}", counter.get())
    })
}

fn find_header<'a>(headers: &'a BTreeMap<String, String>, name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k.eq_ignore_ascii_case(name))
        .map(|(_, v)| v.as_str())
}

/// Sets `name`, dropping differently-cased copies so the receiver sees
/// exactly one value.
fn set_header(headers: &mut BTreeMap<String, String>, name: &str, value: &str) {
    headers.retain(|k, _| !k.eq_ignore_ascii_case(name));
    headers.insert(name.to_string(), value.to_string());
}

/// A minimal in-process HTTP request.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Request {
    /// `GET`, `POST`, ...
    pub method: String,
    /// The path, e.g. `/orders`.
    pub path: String,
    /// Header names keep the caller's case; look them up with [`Request::header`].
    pub headers: BTreeMap<String, String>,
    /// The body.
    pub body: String,
}

impl Request {
    /// A request with no headers and no body.
    pub fn new(method: &str, path: &str) -> Self {
        Request {
            method: method.to_string(),
            path: path.to_string(),
            ..Self::default()
        }
    }

    /// Adds a header and returns the request.
    pub fn with_header(mut self, name: &str, value: &str) -> Self {
        self.headers.insert(name.to_string(), value.to_string());
        self
    }

    /// The value of `name`, case-insensitively.
    pub fn header(&self, name: &str) -> Option<&str> {
        find_header(&self.headers, name)
    }
}

/// A minimal in-process HTTP response.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Response {
    /// HTTP status code.
    pub status: u16,
    /// Response headers.
    pub headers: BTreeMap<String, String>,
    /// The body.
    pub body: String,
}

impl Response {
    /// A response with no headers.
    pub fn new(status: u16, body: &str) -> Self {
        Response {
            status,
            headers: BTreeMap::new(),
            body: body.to_string(),
        }
    }

    /// The value of `name`, case-insensitively.
    pub fn header(&self, name: &str) -> Option<&str> {
        find_header(&self.headers, name)
    }
}

/// The two line formats of the `logaggregation` lesson.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LogFormat {
    /// `ts=.. level=.. msg=..`
    Kv,
    /// `{"ts":..,"level":..,"msg":..}`
    Json,
}

/// [`RequestContext::log`] got a level other than DEBUG, INFO, WARN, ERROR.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UnknownLevel(pub String);

impl fmt::Display for UnknownLevel {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "unknown log level {:?}", self.0)
    }
}

impl std::error::Error for UnknownLevel {}

fn json_string(text: &str) -> String {
    let mut out = String::from("\"");
    for c in text.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if is_control(c) => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn kv_value(text: &str) -> String {
    let mut quote = text.is_empty();
    let mut out = String::from("\"");
    for c in text.chars() {
        quote |= matches!(c, ' ' | '"' | '=' | '\\') || is_control(c);
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            c if c != '\t' && is_control(c) => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    if !quote {
        return text.to_string();
    }
    out.push('"');
    out
}

/// Characters that end a line, or steer a terminal (ESC), for some reader of
/// the log. U+2028 and U+2029 separate lines and paragraphs.
fn is_control(c: char) -> bool {
    c.is_control() || matches!(c, '\u{2028}' | '\u{2029}')
}

/// One line: `ts`, `level`, `msg`, then the fields sorted by key (the layout
/// of the `logaggregation` lesson).
pub fn format_log_line(
    format: LogFormat,
    ts: u64,
    level: &str,
    message: &str,
    fields: &BTreeMap<String, String>,
) -> String {
    match format {
        LogFormat::Json => {
            let mut parts = vec![
                format!("\"ts\":{ts}"),
                format!("\"level\":{}", json_string(level)),
                format!("\"msg\":{}", json_string(message)),
            ];
            parts.extend(
                fields
                    .iter()
                    .map(|(k, v)| format!("{}:{}", json_string(k), json_string(v))),
            );
            format!("{{{}}}", parts.join(","))
        }
        LogFormat::Kv => {
            let mut parts = vec![
                format!("ts={ts}"),
                format!("level={level}"),
                format!("msg={}", kv_value(message)),
            ];
            parts.extend(fields.iter().map(|(k, v)| format!("{k}={}", kv_value(v))));
            parts.join(" ")
        }
    }
}

/// What every request of one service shares: its name, clock, sink and format.
struct Settings {
    service: String,
    id_generator: IdGenerator,
    clock: Clock,
    sink: Sink,
    format: LogFormat,
}

/// Per-request state: the correlation id plus helpers that carry it along.
pub struct RequestContext {
    correlation_id: String,
    settings: Rc<Settings>,
}

impl fmt::Debug for RequestContext {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("RequestContext")
            .field("correlation_id", &self.correlation_id)
            .field("service", &self.settings.service)
            .finish()
    }
}

impl RequestContext {
    /// The id of this request.
    pub fn correlation_id(&self) -> &str {
        &self.correlation_id
    }

    /// The service handling the request.
    pub fn service(&self) -> &str {
        &self.settings.service
    }

    /// Writes one line that always includes `correlation_id`.
    ///
    /// A `correlation_id` in `fields` is overwritten: the context is the
    /// single source of truth, so a stale id cannot leak into the logs.
    ///
    /// # Errors
    /// [`UnknownLevel`] for a level other than DEBUG, INFO, WARN, ERROR (any case).
    pub fn log(
        &self,
        level: &str,
        message: &str,
        fields: &BTreeMap<String, String>,
    ) -> Result<(), UnknownLevel> {
        let upper = level.to_ascii_uppercase();
        if !LEVELS.contains(&upper.as_str()) {
            return Err(UnknownLevel(level.to_string()));
        }
        let mut all = fields.clone();
        all.insert("correlation_id".to_string(), self.correlation_id.clone());
        let s = &self.settings;
        (s.sink)(
            &s.service,
            &format_log_line(s.format, (s.clock)(), &upper, message, &all),
        );
        Ok(())
    }

    /// A copy of `request` that carries this context's id.
    pub fn outgoing(&self, request: &Request) -> Request {
        let mut out = request.clone();
        set_header(&mut out.headers, CORRELATION_HEADER, &self.correlation_id);
        out
    }

    /// Calls another (wrapped) service with the id attached.
    pub fn call(&self, downstream: &Handler, request: &Request) -> Response {
        downstream(&self.outgoing(request))
    }
}

/// Wraps handlers so every request has a correlation id end to end.
#[derive(Clone)]
pub struct CorrelationMiddleware {
    settings: Rc<Settings>,
}

impl fmt::Debug for CorrelationMiddleware {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("CorrelationMiddleware")
            .field("service", &self.settings.service)
            .finish()
    }
}

impl CorrelationMiddleware {
    /// The middleware for one service: `id_generator` makes a new id when
    /// none (or a bad one) arrives, `clock` returns milliseconds for each
    /// line's `ts`, `sink` receives `(service, line)`.
    pub fn new(
        service: &str,
        id_generator: IdGenerator,
        clock: Clock,
        sink: Sink,
        format: LogFormat,
    ) -> Self {
        CorrelationMiddleware {
            settings: Rc::new(Settings {
                service: service.to_string(),
                id_generator,
                clock,
                sink,
                format,
            }),
        }
    }

    /// The incoming id if it is valid, else a new one; the flag says a header
    /// was present but invalid.
    pub fn resolve_id(&self, request: &Request) -> (String, bool) {
        match request.header(CORRELATION_HEADER) {
            Some(incoming) if is_valid_correlation_id(incoming) => (incoming.to_string(), false),
            present => ((self.settings.id_generator)(), present.is_some()),
        }
    }

    /// Turns `handler(request, context)` into a plain [`Handler`].
    pub fn wrap(
        &self,
        handler: impl Fn(&Request, &RequestContext) -> Response + 'static,
    ) -> Handler {
        let middleware = self.clone();
        Rc::new(move |request: &Request| {
            let (id, replaced) = middleware.resolve_id(request);
            let context = RequestContext {
                correlation_id: id.clone(),
                settings: middleware.settings.clone(),
            };
            if replaced {
                // The bad value itself is not logged: it may contain CR/LF or forged fields.
                context
                    .log("WARN", "invalid correlation id replaced", &BTreeMap::new())
                    .expect("WARN is a known level");
            }
            // The handler sees the id in its headers too, exactly once.
            let mut response = handler(&context.outgoing(request), &context);
            set_header(&mut response.headers, CORRELATION_HEADER, &id);
            response
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    type Lines = Rc<RefCell<Vec<String>>>;

    fn recorder() -> (Lines, Sink) {
        let lines: Lines = Rc::new(RefCell::new(Vec::new()));
        let sink: Sink = {
            let lines = lines.clone();
            Rc::new(move |s: &str, l: &str| lines.borrow_mut().push(format!("{s}|{l}")))
        };
        (lines, sink)
    }

    fn middleware(
        service: &str,
        prefix: &str,
        sink: Sink,
        format: LogFormat,
    ) -> CorrelationMiddleware {
        CorrelationMiddleware::new(
            service,
            sequential_ids(prefix),
            Rc::new(|| 1000),
            sink,
            format,
        )
    }

    fn ok(_: &Request, _: &RequestContext) -> Response {
        Response::new(200, "")
    }

    #[test]
    fn validation() {
        for (value, expected) in [
            ("abc", true),
            ("req_1.a-B", true),
            (&"a".repeat(64), true),
            (&"a".repeat(65), false),
            ("", false),
            ("has space", false),
            ("a;b", false),
            ("abc\r\nX: y", false),
            ("café", false),
        ] {
            assert_eq!(is_valid_correlation_id(value), expected, "{value:?}");
        }
    }

    #[test]
    fn sequential_ids_count_from_one() {
        let next = sequential_ids("gw-");
        assert_eq!((next(), next()), ("gw-1".to_string(), "gw-2".to_string()));
    }

    #[test]
    fn missing_header_gets_a_generated_id_echoed_in_the_response() {
        let (lines, sink) = recorder();
        let h = middleware("gw", "gw-", sink, LogFormat::Kv).wrap(ok);
        assert_eq!(
            h(&Request::new("GET", "/")).header(CORRELATION_HEADER),
            Some("gw-1")
        );
        assert!(
            lines.borrow().is_empty(),
            "a missing header must not log a warning"
        );
    }

    #[test]
    fn valid_header_is_reused_case_insensitively_and_echoed_once() {
        let (_, sink) = recorder();
        let h = middleware("gw", "gw-", sink, LogFormat::Kv).wrap(|_, _| {
            let mut r = Response::new(200, "");
            r.headers
                .insert("x-correlation-id".into(), "handler-set".into());
            r
        });
        let response = h(&Request::new("GET", "/").with_header("x-CORRELATION-id", "abc-123"));
        assert_eq!(
            response.headers,
            BTreeMap::from([(CORRELATION_HEADER.to_string(), "abc-123".to_string())])
        );
    }

    #[test]
    fn invalid_header_is_replaced_and_a_warning_logged() {
        let (lines, sink) = recorder();
        let h = middleware("gw", "gw-", sink, LogFormat::Kv).wrap(ok);
        for bad in ["", "has space", &"x".repeat(65), "evil\r\nX-Admin: true"] {
            lines.borrow_mut().clear();
            let response = h(&Request::new("GET", "/").with_header(CORRELATION_HEADER, bad));
            let id = response.header(CORRELATION_HEADER).unwrap().to_string();
            assert!(id.starts_with("gw-"), "{bad:?} was not replaced");
            assert_eq!(
                *lines.borrow(),
                vec![format!("gw|ts=1000 level=WARN msg=\"invalid correlation id replaced\" correlation_id={id}")]
            );
        }
    }

    #[test]
    fn handler_sees_the_id_in_its_request_headers() {
        let (_, sink) = recorder();
        let seen = Rc::new(RefCell::new(BTreeMap::new()));
        let h = {
            let seen = seen.clone();
            middleware("gw", "gw-", sink, LogFormat::Kv).wrap(move |req, ctx| {
                assert_eq!((ctx.correlation_id(), ctx.service()), ("abc", "gw"));
                *seen.borrow_mut() = req.headers.clone();
                Response::new(200, "")
            })
        };
        h(&Request::new("GET", "/")
            .with_header("X-CORRELATION-ID", "abc")
            .with_header("Accept", "*/*"));
        let expected = BTreeMap::from([
            (CORRELATION_HEADER.to_string(), "abc".to_string()),
            ("Accept".into(), "*/*".into()),
        ]);
        assert_eq!(*seen.borrow(), expected);
    }

    #[test]
    fn downstream_call_carries_the_same_id() {
        let (lines, sink) = recorder();
        let pay = middleware("payments", "pay-", sink.clone(), LogFormat::Kv).wrap(|_, ctx| {
            ctx.log("INFO", "paid", &BTreeMap::new()).unwrap();
            Response::new(200, "")
        });
        let orders = middleware("orders", "ord-", sink, LogFormat::Json).wrap(move |_, ctx| {
            let out = ctx
                .outgoing(&Request::new("POST", "/pay").with_header("x-correlation-id", "stale"));
            assert_eq!(out.headers.len(), 1);
            assert_eq!(out.header(CORRELATION_HEADER), Some(ctx.correlation_id()));
            ctx.call(&pay, &Request::new("POST", "/pay"))
        });
        orders(&Request::new("GET", "/"));
        assert_eq!(
            *lines.borrow(),
            vec!["payments|ts=1000 level=INFO msg=paid correlation_id=ord-1"]
        );
    }

    #[test]
    fn log_overrides_a_correlation_id_field_and_rejects_unknown_levels() {
        let (lines, sink) = recorder();
        let h = middleware("gw", "gw-", sink, LogFormat::Json).wrap(|_, ctx| {
            let fields = BTreeMap::from([
                ("correlation_id".to_string(), "forged".to_string()),
                ("b".into(), "2".into()),
            ]);
            ctx.log("info", "hi", &fields).unwrap();
            assert_eq!(
                ctx.log("TRACE", "nope", &BTreeMap::new()),
                Err(UnknownLevel("TRACE".into()))
            );
            Response::new(204, "")
        });
        h(&Request::new("GET", "/"));
        assert_eq!(
            *lines.borrow(),
            vec![r#"gw|{"ts":1000,"level":"INFO","msg":"hi","b":"2","correlation_id":"gw-1"}"#]
        );
    }
}
