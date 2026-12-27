# Log Aggregation

**Collect the logs of every service in one place, in one shape, and query
them.** Services write structured lines in their own format; an aggregator
parses them into one record type, counts what it cannot parse, and answers
questions such as "every WARN or worse from payments between 10:00 and 10:05".

Behaviour matches `fixtures/regression/logaggregation.json`; the exact grammar
is in `designpatterns/contracts/microservices_observability.md`.

## How it works

```text
orders   {"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}  ─┐
payments ts=1010 level=ERROR msg="card declined" order_id=42               ─┼─> Aggregator ─> query(...)
gateway  garbage line                                                       ─┘     (dropped: 1)
```

- `ServiceLogger::new(service, LogFormat::Json | LogFormat::Kv, clock, sink)` writes one line per
  `log(level, message, fields)`: `ts`, `level`, `msg`, then the fields sorted
  by key. `sink(service, line)` is usually `Aggregator.ingest`.
- `Aggregator.ingest(service, line)` trims the line, picks the parser (`{`
  means JSON, anything else `key=value`) and stores a `LogRecord(timestamp_ms,
  service, level, message, fields)`. The service comes from the shipper, not
  from the line. A line that breaks any rule is dropped and counted; `ingest`
  never raises.
- `query(&LogQuery { service, min_level, from_ts, to_ts, fields })` ANDs every part
  that is set. `from_ts` is inclusive and `to_ts` exclusive. Results are sorted
  by timestamp, then by arrival order, so a line that arrived late still lands
  in the right place.
- `count_by_level(query)` returns all four levels, zero included.

## When to use

- More than a couple of services or instances: nobody can `ssh` into each box
  and `grep`.
- Containers that come and go: their local logs vanish with them.

## Trade-offs

- Pro: one query answers questions that span services (especially together
  with a correlation id).
- Pro: structured fields make queries exact instead of regex guesses.
- Con: a central pipeline to run and pay for; volume grows with traffic.
- Con: every service must agree on a few field names (`ts`, `level`, `msg`,
  `correlation_id`); free text does not aggregate well.
- Con: strict parsing loses lines. Count the drops and alert on them, or a
  broken logger goes unnoticed.

## API

Module `designpatterns::microservices::logaggregation`.

```rust
pub enum LogLevel { Debug, Info, Warn, Error }  // ordered; as_str() "WARN"; LogLevel::ALL
impl LogLevel { pub fn parse(text: &str) -> Result<LogLevel, LogError> }  // case-insensitive
pub enum LogError { UnknownLevel(String), InvalidRange { from_ts, to_ts } }

pub struct LogRecord { pub timestamp_ms: u64, pub service: String, pub level: LogLevel,
                       pub message: String, pub fields: BTreeMap<String, String> }

pub fn parse_line(service: &str, line: &str) -> Option<LogRecord>;  // also parse_json_line, parse_key_value_line
pub fn format_json_line(ts: u64, level: LogLevel, message: &str, fields: &BTreeMap<String, String>) -> String;
pub fn format_key_value_line(ts: u64, level: LogLevel, message: &str, fields: &BTreeMap<String, String>) -> String;

pub type Clock = Rc<dyn Fn() -> u64>;
pub type Sink = Rc<dyn Fn(&str, &str)>;              // (service, line)
impl ServiceLogger {
    pub fn new(service: &str, format: LogFormat, clock: Clock, sink: Sink) -> Self; // LogFormat::Json | Kv
    pub fn log(&self, level: LogLevel, message: &str, fields: &BTreeMap<String, String>) -> String;
}

pub struct LogQuery { pub service: Option<String>, pub min_level: Option<String>,
                      pub from_ts: Option<u64>, pub to_ts: Option<u64>, pub fields: BTreeMap<String, String> }
impl LogQuery { new(), service(name), min_level(level), time_range(from, to), field(key, value) } // builders

impl Aggregator {
    pub fn new() -> Self;
    pub fn ingest(&self, service: &str, line: &str) -> bool;
    pub fn records(&self) -> Vec<LogRecord>;
    pub fn dropped_count(&self) -> usize;
    pub fn query(&self, q: &LogQuery) -> Result<Vec<LogRecord>, LogError>;
    pub fn count_by_level(&self, q: &LogQuery) -> Result<BTreeMap<LogLevel, usize>, LogError>;
}
```

The crate has no runtime dependencies, so JSON lines are read by a small
flat-object reader in the module: strings, integers of up to 18 digits and
booleans are accepted; `1.0`, `1e3`, `null`, nested values and anything after
the object make the line unparseable.

## Usage

```rust
use std::cell::Cell;
use std::collections::BTreeMap;
use std::rc::Rc;
use designpatterns::microservices::logaggregation::*;

let now = Rc::new(Cell::new(1000u64));
let clock: Clock = { let now = now.clone(); Rc::new(move || now.get()) };
let logs = Rc::new(Aggregator::new());
let sink: Sink = { let logs = logs.clone(); Rc::new(move |s: &str, l: &str| { logs.ingest(s, l); }) };
let orders = ServiceLogger::new("orders", LogFormat::Json, clock.clone(), sink.clone());
let payments = ServiceLogger::new("payments", LogFormat::Kv, clock, sink);

let order = BTreeMap::from([("order_id".to_string(), "42".to_string())]);
orders.log(LogLevel::Info, "order created", &order);
now.set(1010);
payments.log(LogLevel::Error, "card declined", &order);
logs.ingest("payments", "not a log line");

let hits = logs.query(&LogQuery::new().min_level("WARN").field("order_id", "42")).unwrap();
assert_eq!((hits[0].service.as_str(), hits[0].message.as_str()), ("payments", "card declined"));
assert_eq!(logs.dropped_count(), 1);
```

## Common mistakes

- Sorting by arrival time: lines from different hosts arrive out of order.
- An unstable sort, so lines with the same millisecond shuffle between runs.
- Letting one malformed line raise and stop the whole pipeline, or silently
  dropping lines without counting them.
- Accepting floats or huge integers in JSON: they lose precision in some
  languages (`2^53` in JavaScript), so two consumers disagree.
- Inclusive `to_ts`: two adjacent windows then count the boundary line twice.
- Writing values unquoted in `key=value` lines when they contain spaces or
  `=`, so the parser reads them as extra keys.
- Escaping only `\n`. A carriage return, U+2028 or a terminal escape (ESC) in a
  value can still fake or hide a line for some readers of the log. The
  formatters here write every control character as an escape, tab excepted in
  `key=value` lines.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_logaggregation
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
