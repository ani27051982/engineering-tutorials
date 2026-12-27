//! # Log aggregation
//!
//! Collect the logs of every service in one searchable place. Each service
//! writes structured lines in its own format; this lesson has two:
//!
//! * JSON lines: `{"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}`
//! * `key=value` text: `ts=1000 level=INFO msg="order created" order_id=42`
//!
//! The [`Aggregator`] receives every line together with the name of the
//! service that wrote it (a log shipper knows which container it tails),
//! parses both formats into one [`LogRecord`] shape, drops and counts lines it
//! cannot parse, and answers queries by service, minimum level, time range and
//! field values. Results are sorted by timestamp, then by arrival order, so a
//! line that arrives late still shows up in the right place.
//!
//! The crate has no runtime dependencies, so JSON lines are read by a small
//! parser for exactly what the contract allows: one flat object whose values
//! are strings, integers (at most 18 digits) or booleans. Anything else
//! (`null`, fractions, exponents, nested objects or arrays) drops the line.
//!
//! Behaviour matches `designpatterns/fixtures/regression/logaggregation.json`;
//! the exact grammar is in `designpatterns/contracts/microservices_observability.md`.
//!
//! ```
//! use std::collections::BTreeMap;
//! use std::rc::Rc;
//! use std::cell::Cell;
//! use designpatterns::microservices::logaggregation::*;
//!
//! let now = Rc::new(Cell::new(1000u64));
//! let logs = Rc::new(Aggregator::new());
//! let clock = { let now = now.clone(); Rc::new(move || now.get()) };
//! let sink: Sink = { let logs = logs.clone(); Rc::new(move |service: &str, line: &str| { logs.ingest(service, line); }) };
//! let orders = ServiceLogger::new("orders", LogFormat::Json, clock.clone(), sink.clone());
//! let payments = ServiceLogger::new("payments", LogFormat::Kv, clock, sink);
//!
//! let order = BTreeMap::from([("order_id".to_string(), "42".to_string())]);
//! orders.log(LogLevel::Info, "order created", &order);
//! now.set(1010);
//! payments.log(LogLevel::Error, "card declined", &order);
//! logs.ingest("payments", "not a log line");
//!
//! let hits = logs.query(&LogQuery::new().min_level("WARN").field("order_id", "42")).unwrap();
//! assert_eq!(hits.len(), 1);
//! assert_eq!((hits[0].service.as_str(), hits[0].message.as_str()), ("payments", "card declined"));
//! assert_eq!(logs.dropped_count(), 1);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::collections::BTreeMap;
use std::fmt;
use std::rc::Rc;

/// Severity. The derived order is the order of severity, so
/// `level >= LogLevel::Warn` just works.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum LogLevel {
    /// Detail for developers.
    Debug,
    /// Normal operation.
    Info,
    /// Something unexpected that was handled.
    Warn,
    /// Something failed.
    Error,
}

impl LogLevel {
    /// Every level, least severe first.
    pub const ALL: [LogLevel; 4] = [
        LogLevel::Debug,
        LogLevel::Info,
        LogLevel::Warn,
        LogLevel::Error,
    ];

    /// Upper-case name: `DEBUG`, `INFO`, `WARN`, `ERROR`.
    pub fn as_str(self) -> &'static str {
        match self {
            LogLevel::Debug => "DEBUG",
            LogLevel::Info => "INFO",
            LogLevel::Warn => "WARN",
            LogLevel::Error => "ERROR",
        }
    }

    /// Case-insensitive lookup.
    ///
    /// # Errors
    /// [`LogError::UnknownLevel`] for anything else, e.g. `warning`.
    pub fn parse(text: &str) -> Result<LogLevel, LogError> {
        let upper = text.to_uppercase();
        LogLevel::ALL
            .into_iter()
            .find(|l| l.as_str() == upper)
            .ok_or_else(|| LogError::UnknownLevel(text.to_string()))
    }
}

impl fmt::Display for LogLevel {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Errors from queries.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum LogError {
    /// A level name other than DEBUG, INFO, WARN, ERROR.
    UnknownLevel(String),
    /// `from_ts` is after `to_ts`.
    InvalidRange {
        /// Inclusive start.
        from_ts: u64,
        /// Exclusive end.
        to_ts: u64,
    },
}

impl fmt::Display for LogError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            LogError::UnknownLevel(text) => write!(f, "unknown log level {text:?}"),
            LogError::InvalidRange { from_ts, to_ts } => {
                write!(f, "from_ts {from_ts} is after to_ts {to_ts}")
            }
        }
    }
}

impl std::error::Error for LogError {}

/// The one shape every line is parsed into.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LogRecord {
    /// When the line was written, in milliseconds.
    pub timestamp_ms: u64,
    /// The service the shipper says it came from.
    pub service: String,
    /// Severity.
    pub level: LogLevel,
    /// The `msg` value.
    pub message: String,
    /// Every key except `ts`, `level` and `msg`, values as strings.
    pub fields: BTreeMap<String, String>,
}

/// Keeps every integer inside a signed 64-bit range in every language of the repo.
const MAX_INT_DIGITS: usize = 18;

/// What kind of JSON value a field had; `ts` must be an integer, `level` and
/// `msg` strings.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Kind {
    Str,
    Int,
    Bool,
}

fn to_record(service: &str, values: BTreeMap<String, String>) -> Option<LogRecord> {
    let ts = values.get("ts")?;
    if ts.is_empty() || ts.len() > MAX_INT_DIGITS || !ts.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let level = LogLevel::parse(values.get("level")?).ok()?;
    let message = values.get("msg")?.clone();
    let timestamp_ms = ts.parse().ok()?; // at most 18 digits: always fits
    let fields = values
        .into_iter()
        .filter(|(k, _)| !matches!(k.as_str(), "ts" | "level" | "msg"))
        .collect();
    Some(LogRecord {
        timestamp_ms,
        service: service.to_string(),
        level,
        message,
        fields,
    })
}

/// A cursor over one JSON line. Every method returns `None` on a syntax error
/// or on a value the contract does not allow.
struct JsonReader<'a> {
    chars: std::iter::Peekable<std::str::Chars<'a>>,
}

impl JsonReader<'_> {
    fn skip_ws(&mut self) {
        while matches!(self.chars.peek(), Some(' ' | '\t' | '\n' | '\r')) {
            self.chars.next();
        }
    }

    fn expect(&mut self, wanted: char) -> Option<()> {
        (self.chars.next()? == wanted).then_some(())
    }

    fn hex4(&mut self) -> Option<u32> {
        let mut v = 0;
        for _ in 0..4 {
            v = v * 16 + self.chars.next()?.to_digit(16)?;
        }
        Some(v)
    }

    fn string(&mut self) -> Option<String> {
        self.expect('"')?;
        let mut out = String::new();
        loop {
            match self.chars.next()? {
                '"' => return Some(out),
                '\\' => match self.chars.next()? {
                    '"' => out.push('"'),
                    '\\' => out.push('\\'),
                    '/' => out.push('/'),
                    'b' => out.push('\u{8}'),
                    'f' => out.push('\u{c}'),
                    'n' => out.push('\n'),
                    'r' => out.push('\r'),
                    't' => out.push('\t'),
                    'u' => {
                        let first = self.hex4()?;
                        let code = if (0xD800..0xDC00).contains(&first) {
                            // A high surrogate must be followed by a low one. A
                            // lone surrogate cannot live in a Rust String, so
                            // such a line is dropped.
                            self.expect('\\')?;
                            self.expect('u')?;
                            let second = self.hex4()?;
                            if !(0xDC00..0xE000).contains(&second) {
                                return None;
                            }
                            0x10000 + ((first - 0xD800) << 10) + (second - 0xDC00)
                        } else {
                            first
                        };
                        out.push(char::from_u32(code)?);
                    }
                    _ => return None,
                },
                c if (c as u32) < 0x20 => return None, // raw control characters are not JSON
                c => out.push(c),
            }
        }
    }

    /// An integer kept as its source text; fractions and exponents are rejected.
    fn integer(&mut self) -> Option<String> {
        let mut text = String::new();
        if self.chars.peek() == Some(&'-') {
            text.push('-');
            self.chars.next();
        }
        let digits_start = text.len();
        while let Some(c) = self.chars.peek().copied().filter(char::is_ascii_digit) {
            text.push(c);
            self.chars.next();
        }
        let digits = &text[digits_start..];
        // "01" is not JSON; "1.5" and "1e3" are numbers but not integers.
        if digits.is_empty()
            || (digits.len() > 1 && digits.starts_with('0'))
            || digits.len() > MAX_INT_DIGITS
        {
            return None;
        }
        if matches!(self.chars.peek(), Some('.' | 'e' | 'E')) {
            return None;
        }
        Some(text)
    }

    fn literal(&mut self, word: &str) -> Option<()> {
        word.chars().try_for_each(|c| self.expect(c))
    }

    fn value(&mut self) -> Option<(Kind, String)> {
        match *self.chars.peek()? {
            '"' => Some((Kind::Str, self.string()?)),
            't' => self
                .literal("true")
                .map(|_| (Kind::Bool, "true".to_string())),
            'f' => self
                .literal("false")
                .map(|_| (Kind::Bool, "false".to_string())),
            '-' | '0'..='9' => Some((Kind::Int, self.integer()?)),
            _ => None, // null, objects, arrays, NaN, ...
        }
    }

    /// One flat object and nothing after it but whitespace. A duplicated key
    /// keeps its last value, as in every JSON library of the repo.
    fn object(&mut self) -> Option<BTreeMap<String, (Kind, String)>> {
        let mut out = BTreeMap::new();
        self.skip_ws();
        self.expect('{')?;
        self.skip_ws();
        if self.chars.peek() == Some(&'}') {
            self.chars.next();
        } else {
            loop {
                self.skip_ws();
                let key = self.string()?;
                self.skip_ws();
                self.expect(':')?;
                self.skip_ws();
                let value = self.value()?;
                out.insert(key, value);
                self.skip_ws();
                match self.chars.next()? {
                    ',' => continue,
                    '}' => break,
                    _ => return None,
                }
            }
        }
        self.skip_ws();
        self.chars.peek().is_none().then_some(out)
    }
}

/// Parses one JSON object line; `None` if it breaks any rule of the contract.
pub fn parse_json_line(service: &str, line: &str) -> Option<LogRecord> {
    let object = JsonReader {
        chars: line.chars().peekable(),
    }
    .object()?;
    // "ts":"1000" is a string, not a timestamp; "msg":42 is not a message.
    for (key, kind) in [("ts", Kind::Int), ("level", Kind::Str), ("msg", Kind::Str)] {
        if object.get(key).is_some_and(|(k, _)| *k != kind) {
            return None;
        }
    }
    to_record(
        service,
        object.into_iter().map(|(k, (_, v))| (k, v)).collect(),
    )
}

fn is_key(key: &str) -> bool {
    let mut bytes = key.bytes();
    matches!(bytes.next(), Some(b) if b.is_ascii_alphabetic() || b == b'_')
        && bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'.')
}

/// Parses `key=value` tokens separated by spaces; `None` on any syntax error.
///
/// A value is bare (up to the next space, no `"`, may be empty) or
/// double-quoted with the escapes `\"`, `\\`, `\n`, `\r` and `\uXXXX`.
pub fn parse_key_value_line(service: &str, line: &str) -> Option<LogRecord> {
    let bytes = line.as_bytes(); // every delimiter is ASCII, so byte offsets stay on char boundaries
    let n = bytes.len();
    let mut values = BTreeMap::new();
    let mut i = 0;
    while i < n {
        if bytes[i] == b' ' {
            i += 1;
            continue;
        }
        let eq = line[i..].find('=').map(|p| p + i)?; // a token without '='
        if line[i..eq].contains(' ') {
            return None;
        }
        let key = &line[i..eq];
        if !is_key(key) {
            return None;
        }
        i = eq + 1;
        if i < n && bytes[i] == b'"' {
            i += 1;
            let mut value = String::new();
            loop {
                let c = line[i..].chars().next()?; // None: missing closing quote
                match c {
                    '"' => {
                        i += 1;
                        break;
                    }
                    '\\' => {
                        match bytes.get(i + 1)? {
                            b'"' => value.push('"'),
                            b'\\' => value.push('\\'),
                            b'n' => value.push('\n'),
                            b'r' => value.push('\r'),
                            b'u' => {
                                let hex = line.get(i + 2..i + 6)?;
                                if !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
                                    return None; // from_str_radix would take a "+"
                                }
                                // None for a surrogate: half of a pair is not a character.
                                value.push(char::from_u32(u32::from_str_radix(hex, 16).ok()?)?);
                                i += 4;
                            }
                            _ => return None,
                        }
                        i += 2;
                    }
                    c => {
                        value.push(c);
                        i += c.len_utf8();
                    }
                }
            }
            if i < n && bytes[i] != b' ' {
                return None; // msg="a"b is ambiguous: refuse it
            }
            values.insert(key.to_string(), value);
        } else {
            let end = line[i..].find(' ').map_or(n, |p| p + i);
            let value = &line[i..end];
            if value.contains('"') {
                return None;
            }
            values.insert(key.to_string(), value.to_string());
            i = end;
        }
    }
    to_record(service, values)
}

/// Trims spaces, tabs, CR and LF, detects the format (`{` means JSON) and
/// parses; `None` for an unparseable or empty line.
pub fn parse_line(service: &str, line: &str) -> Option<LogRecord> {
    let line = line.trim_matches(&[' ', '\t', '\r', '\n'][..]);
    if line.is_empty() {
        None
    } else if line.starts_with('{') {
        parse_json_line(service, line)
    } else {
        parse_key_value_line(service, line)
    }
}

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

/// Quotes only when a bare value would be misread by the parser.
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

/// `ts`, `level`, `msg`, then the fields sorted by key, as one compact JSON
/// object with string values.
pub fn format_json_line(
    ts: u64,
    level: LogLevel,
    message: &str,
    fields: &BTreeMap<String, String>,
) -> String {
    let mut parts = vec![
        format!("\"ts\":{ts}"),
        format!("\"level\":\"{level}\""),
        format!("\"msg\":{}", json_string(message)),
    ];
    parts.extend(
        fields
            .iter()
            .map(|(k, v)| format!("{}:{}", json_string(k), json_string(v))),
    );
    format!("{{{}}}", parts.join(","))
}

/// `ts=.. level=.. msg=..`, then the fields sorted by key, quoting values
/// where needed.
pub fn format_key_value_line(
    ts: u64,
    level: LogLevel,
    message: &str,
    fields: &BTreeMap<String, String>,
) -> String {
    let mut parts = vec![
        format!("ts={ts}"),
        format!("level={level}"),
        format!("msg={}", kv_value(message)),
    ];
    parts.extend(fields.iter().map(|(k, v)| format!("{k}={}", kv_value(v))));
    parts.join(" ")
}

/// The two line formats.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LogFormat {
    /// One JSON object per line.
    Json,
    /// `key=value` text.
    Kv,
}

/// Returns the current time in milliseconds.
pub type Clock = Rc<dyn Fn() -> u64>;

/// Receives `(service, line)`; usually wraps [`Aggregator::ingest`].
pub type Sink = Rc<dyn Fn(&str, &str)>;

/// What a service uses to write structured lines in its chosen format.
#[derive(Clone)]
pub struct ServiceLogger {
    service: String,
    format: LogFormat,
    clock: Clock,
    sink: Sink,
}

impl fmt::Debug for ServiceLogger {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ServiceLogger")
            .field("service", &self.service)
            .field("format", &self.format)
            .finish()
    }
}

impl ServiceLogger {
    /// A logger for `service`; `clock` returns milliseconds.
    pub fn new(service: &str, format: LogFormat, clock: Clock, sink: Sink) -> Self {
        ServiceLogger {
            service: service.to_string(),
            format,
            clock,
            sink,
        }
    }

    /// Formats one line, hands it to the sink and returns it.
    pub fn log(&self, level: LogLevel, message: &str, fields: &BTreeMap<String, String>) -> String {
        let ts = (self.clock)();
        let line = match self.format {
            LogFormat::Json => format_json_line(ts, level, message, fields),
            LogFormat::Kv => format_key_value_line(ts, level, message, fields),
        };
        (self.sink)(&self.service, &line);
        line
    }
}

/// Filters combined with AND; `None` (or no fields) means "do not filter on
/// this". `from_ts` is inclusive and `to_ts` exclusive, so adjacent windows
/// never count a line twice. `min_level` is a name so that an unknown level
/// is reported by [`Aggregator::query`], as in every language of the repo.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LogQuery {
    /// Only this service.
    pub service: Option<String>,
    /// Only this level or more severe.
    pub min_level: Option<String>,
    /// Only `ts >= from_ts`.
    pub from_ts: Option<u64>,
    /// Only `ts < to_ts`.
    pub to_ts: Option<u64>,
    /// Only records whose fields have all these values.
    pub fields: BTreeMap<String, String>,
}

impl LogQuery {
    /// A query that matches everything.
    pub fn new() -> Self {
        Self::default()
    }

    /// Restricts to one service.
    pub fn service(mut self, name: &str) -> Self {
        self.service = Some(name.to_string());
        self
    }

    /// Restricts to `level` or more severe.
    pub fn min_level(mut self, level: &str) -> Self {
        self.min_level = Some(level.to_string());
        self
    }

    /// Restricts to `from_ts <= ts < to_ts`.
    pub fn time_range(mut self, from_ts: u64, to_ts: u64) -> Self {
        self.from_ts = Some(from_ts);
        self.to_ts = Some(to_ts);
        self
    }

    /// Requires `fields[key] == value`.
    pub fn field(mut self, key: &str, value: &str) -> Self {
        self.fields.insert(key.to_string(), value.to_string());
        self
    }
}

/// Collects lines from many services and answers queries.
///
/// Every service's logger writes into the same aggregator, so it takes `&self`
/// and keeps its state in `RefCell`/`Cell` (single-threaded, like the other
/// in-process lessons); share it with `Rc`.
#[derive(Debug, Default)]
pub struct Aggregator {
    records: RefCell<Vec<LogRecord>>,
    dropped: Cell<usize>,
}

impl Aggregator {
    /// An empty aggregator.
    pub fn new() -> Self {
        Self::default()
    }

    /// Parses and stores one line. Returns `false` (and counts the line as
    /// dropped) when it cannot be parsed; one malformed line must not stop
    /// the pipeline.
    pub fn ingest(&self, service: &str, line: &str) -> bool {
        match parse_line(service, line) {
            Some(record) => {
                self.records.borrow_mut().push(record);
                true
            }
            None => {
                self.dropped.set(self.dropped.get() + 1);
                false
            }
        }
    }

    /// Every stored record, in arrival order.
    pub fn records(&self) -> Vec<LogRecord> {
        self.records.borrow().clone()
    }

    /// How many lines could not be parsed.
    pub fn dropped_count(&self) -> usize {
        self.dropped.get()
    }

    /// Matching records sorted by timestamp, then arrival order.
    ///
    /// # Errors
    /// [`LogError::UnknownLevel`] or [`LogError::InvalidRange`].
    pub fn query(&self, q: &LogQuery) -> Result<Vec<LogRecord>, LogError> {
        let min_level = q.min_level.as_deref().map(LogLevel::parse).transpose()?;
        if let (Some(from_ts), Some(to_ts)) = (q.from_ts, q.to_ts) {
            if from_ts > to_ts {
                return Err(LogError::InvalidRange { from_ts, to_ts });
            }
        }
        let mut hits: Vec<LogRecord> = self
            .records
            .borrow()
            .iter()
            .filter(|r| {
                q.service.as_ref().is_none_or(|s| &r.service == s)
                    && min_level.is_none_or(|l| r.level >= l)
                    && q.from_ts.is_none_or(|t| r.timestamp_ms >= t)
                    && q.to_ts.is_none_or(|t| r.timestamp_ms < t)
                    && q.fields.iter().all(|(k, v)| r.fields.get(k) == Some(v))
            })
            .cloned()
            .collect();
        // sort_by_key is stable, so equal timestamps keep arrival order.
        hits.sort_by_key(|r| r.timestamp_ms);
        Ok(hits)
    }

    /// Matching records per level; every level is present, zero included.
    ///
    /// # Errors
    /// Same as [`Aggregator::query`].
    pub fn count_by_level(&self, q: &LogQuery) -> Result<BTreeMap<LogLevel, usize>, LogError> {
        let mut counts: BTreeMap<LogLevel, usize> =
            LogLevel::ALL.into_iter().map(|l| (l, 0)).collect();
        for r in self.query(q)? {
            *counts.entry(r.level).or_default() += 1;
        }
        Ok(counts)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fields(pairs: &[(&str, &str)]) -> BTreeMap<String, String> {
        pairs
            .iter()
            .map(|(k, v)| (k.to_string(), v.to_string()))
            .collect()
    }

    fn parse(line: &str) -> LogRecord {
        parse_line("svc", line).unwrap_or_else(|| panic!("dropped: {line}"))
    }

    #[test]
    fn json_line_becomes_a_record_with_string_fields() {
        let r = parse(
            r#"{"ts":1000,"level":"info","msg":"order created","order_id":42,"vip":true,"user":"ada"}"#,
        );
        assert_eq!(
            r,
            LogRecord {
                timestamp_ms: 1000,
                service: "svc".into(),
                level: LogLevel::Info,
                message: "order created".into(),
                fields: fields(&[("order_id", "42"), ("vip", "true"), ("user", "ada")]),
            }
        );
    }

    #[test]
    fn key_value_line_becomes_the_same_shape() {
        let r = parse(r#"ts=1000 level=INFO msg="order created" order_id=42"#);
        assert_eq!(
            (r.timestamp_ms, r.level, r.message.as_str()),
            (1000, LogLevel::Info, "order created")
        );
        assert_eq!(r.fields, fields(&[("order_id", "42")]));
    }

    #[test]
    fn key_value_quoting_and_escapes() {
        let r =
            parse(r#"ts=1  level=WARN   msg="say \"hi\"\nC:\\tmp é" empty="" bare= url=/a?b=c"#);
        assert_eq!(r.message, "say \"hi\"\nC:\\tmp é");
        assert_eq!(
            r.fields,
            fields(&[("empty", ""), ("bare", ""), ("url", "/a?b=c")])
        );
        assert_eq!(parse("ts=1 level=INFO msg=x k=1 k=2").fields["k"], "2");
    }

    #[test]
    fn json_escapes_and_whitespace() {
        let r = parse(" { \"ts\" : 5 , \"level\" : \"DEBUG\" , \"msg\" : \"a\\u00e9\\ud83d\\ude00\\/\\t\" , \"n\" : -123456789012345678 } \r\n");
        assert_eq!(r.message, "aé😀/\t");
        assert_eq!(r.fields["n"], "-123456789012345678");
        assert_eq!(
            parse(r#"{"ts":1,"level":"INFO","msg":"x","k":"a","k":"b"}"#).fields["k"],
            "b"
        );
    }

    #[test]
    fn unparseable_lines_are_rejected() {
        for line in [
            "",
            "   ",
            "garbage",
            "ts=1 level=INFO",
            "ts=1 level=warning msg=x",
            "ts=-1 level=INFO msg=x",
            "ts=1 level=INFO msg=x oops",
            r#"ts=1 level=INFO msg="open"#,
            r#"ts=1 level=INFO msg="a"b"#,
            r#"ts=1 level=INFO msg=a"b"#,
            r#"ts=1 level=INFO msg="bad \t escape""#,
            "1x=2 ts=1 level=INFO msg=x",
            "ts=1234567890123456789 level=INFO msg=x",
            r#"{"ts":1,"level":"INFO","msg":"x""#,
            r#"{"ts":1,"level":"INFO","msg":"x"} trailing"#,
            r#"{"ts":1,"level":"INFO","msg":"x"}{}"#,
            r#"{"ts":1.5,"level":"INFO","msg":"x"}"#,
            r#"{"ts":1,"level":"INFO","msg":"x","r":1e3}"#,
            r#"{"ts":01,"level":"INFO","msg":"x"}"#,
            r#"{"ts":"1","level":"INFO","msg":"x"}"#,
            r#"{"ts":1,"level":"INFO","msg":42}"#,
            r#"{"ts":1,"level":"INFO","msg":"x","n":null}"#,
            r#"{"ts":1,"level":"INFO","msg":"x","o":{}}"#,
            r#"{"ts":1,"level":"INFO","msg":"x","a":[]}"#,
            r#"{"ts":1,"level":"INFO","msg":"x","big":1234567890123456789}"#,
            r#"{"ts":1,"level":"INFO","msg":"x","t":tru}"#,
            r#"{"ts":1,"level":"INFO","msg":"\ud800"}"#,
            "{\"ts\":1,\"level\":\"INFO\",\"msg\":\"raw\u{1}control\"}",
            r#"{"ts":1,"level":"INFO","msg":"x",}"#,
            "{}",
        ] {
            assert_eq!(parse_line("s", line), None, "{line}");
        }
    }

    #[test]
    fn formatters_round_trip() {
        let f = fields(&[
            ("reason", "insufficient funds"),
            ("empty", ""),
            ("eq", "a=b"),
            ("q", "say \"hi\""),
            ("p", "C:\\tmp\nx"),
        ]);
        for line in [
            format_json_line(1001, LogLevel::Warn, "card\tdeclined \u{1}", &f),
            format_key_value_line(1001, LogLevel::Warn, "card declined", &f),
        ] {
            let r = parse(&line);
            assert_eq!(
                (r.timestamp_ms, r.level, &r.fields),
                (1001, LogLevel::Warn, &f),
                "{line}"
            );
        }
        assert_eq!(
            format_key_value_line(0, LogLevel::Debug, "tick", &BTreeMap::new()),
            "ts=0 level=DEBUG msg=tick"
        );
        assert_eq!(
            format_json_line(
                1,
                LogLevel::Info,
                "x",
                &fields(&[("b", "2"), ("a", "\u{1}")])
            ),
            r#"{"ts":1,"level":"INFO","msg":"x","a":"\u0001","b":"2"}"#
        );
    }

    #[test]
    fn service_logger_writes_through_the_sink() {
        let got = Rc::new(RefCell::new(Vec::new()));
        let sink: Sink = {
            let got = got.clone();
            Rc::new(move |s: &str, l: &str| got.borrow_mut().push(format!("{s}|{l}")))
        };
        let logger = ServiceLogger::new("orders", LogFormat::Kv, Rc::new(|| 7), sink);
        let line = logger.log(
            LogLevel::Info,
            "order created",
            &fields(&[("order_id", "42")]),
        );
        assert_eq!(line, r#"ts=7 level=INFO msg="order created" order_id=42"#);
        assert_eq!(*got.borrow(), vec![format!("orders|{line}")]);
    }

    fn sample() -> Aggregator {
        let a = Aggregator::new();
        a.ingest(
            "orders",
            r#"{"ts":30,"level":"WARN","msg":"c","order_id":"1"}"#,
        );
        a.ingest("payments", "ts=10 level=INFO msg=a order_id=1");
        a.ingest("payments", "not a line");
        a.ingest("orders", "ts=20 level=ERROR msg=b order_id=2");
        a.ingest("gateway", "ts=10 level=DEBUG msg=a2");
        a
    }

    fn messages(a: &Aggregator, q: &LogQuery) -> Vec<String> {
        a.query(q).unwrap().into_iter().map(|r| r.message).collect()
    }

    #[test]
    fn ingest_counts_dropped_lines_and_keeps_arrival_order() {
        let a = sample();
        assert_eq!(a.dropped_count(), 1);
        let arrival: Vec<String> = a.records().into_iter().map(|r| r.message).collect();
        assert_eq!(arrival, vec!["c", "a", "b", "a2"]);
    }

    #[test]
    fn query_sorts_by_time_then_arrival() {
        assert_eq!(
            messages(&sample(), &LogQuery::new()),
            vec!["a", "a2", "b", "c"]
        );
    }

    #[test]
    fn query_filters_combine_with_and() {
        let a = sample();
        assert_eq!(
            messages(&a, &LogQuery::new().service("orders")),
            vec!["b", "c"]
        );
        assert_eq!(
            messages(&a, &LogQuery::new().min_level("warn")),
            vec!["b", "c"]
        );
        assert_eq!(
            messages(&a, &LogQuery::new().time_range(10, 30)),
            vec!["a", "a2", "b"]
        );
        assert!(messages(&a, &LogQuery::new().time_range(10, 10)).is_empty());
        assert_eq!(
            messages(&a, &LogQuery::new().field("order_id", "1")),
            vec!["a", "c"]
        );
        assert!(messages(
            &a,
            &LogQuery::new()
                .service("orders")
                .field("order_id", "1")
                .min_level("ERROR")
        )
        .is_empty());
    }

    #[test]
    fn invalid_queries_are_errors() {
        let a = sample();
        assert_eq!(
            a.query(&LogQuery::new().min_level("TRACE")),
            Err(LogError::UnknownLevel("TRACE".into()))
        );
        assert_eq!(
            a.query(&LogQuery::new().time_range(10, 5)),
            Err(LogError::InvalidRange {
                from_ts: 10,
                to_ts: 5
            })
        );
        assert!(a
            .count_by_level(&LogQuery::new().min_level("loud"))
            .is_err());
    }

    #[test]
    fn count_by_level_includes_zero_counts() {
        let counts = sample()
            .count_by_level(&LogQuery::new().service("orders"))
            .unwrap();
        let expected: BTreeMap<LogLevel, usize> = [
            (LogLevel::Debug, 0),
            (LogLevel::Info, 0),
            (LogLevel::Warn, 1),
            (LogLevel::Error, 1),
        ]
        .into();
        assert_eq!(counts, expected);
    }

    #[test]
    fn level_parse_is_case_insensitive() {
        assert_eq!(LogLevel::parse("Error"), Ok(LogLevel::Error));
        assert!(LogLevel::parse("warning").is_err());
        assert!(LogLevel::Warn > LogLevel::Info);
    }
}
