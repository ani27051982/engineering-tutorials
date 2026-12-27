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

- `ServiceLogger$new(service, "json" | "kv", clock, sink)` writes one line per
  `log(level, message, fields)`: `ts`, `level`, `msg`, then the fields sorted
  by key. `sink(service, line)` is usually `Aggregator.ingest`.
- `Aggregator.ingest(service, line)` trims the line, picks the parser (`{`
  means JSON, anything else `key=value`) and stores a `LogRecord(timestamp_ms,
  service, level, message, fields)`. The service comes from the shipper, not
  from the line. A line that breaks any rule is dropped and counted; `ingest`
  never raises.
- `query(log_query(service, min_level, from_ts, to_ts, fields))` ANDs every part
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

File `microservices/logaggregation/logaggregation.R` (loaded by `load_all.R`).

```r
LOG_LEVELS                              # c("DEBUG", "INFO", "WARN", "ERROR"), least severe first
parse_log_level(text)                   # "warn" -> "WARN"; unknown_level_error

log_record(timestamp_ms, service, level, message, fields)   # fields: named list of strings
parse_log_line(service, line)           # log_record or NULL; also parse_json_line, parse_key_value_line
format_json_line(ts, level, message, fields = list())
format_key_value_line(ts, level, message, fields = list())

logger <- ServiceLogger$new(service, "json" | "kv", clock, sink)  # sink: function(service, line)
logger$log(level, message, fields = list())                       # returns the line invisibly

log_query(service = NULL, min_level = NULL, from_ts = NULL, to_ts = NULL, fields = list())

agg <- Aggregator$new()
agg$ingest(service, line)               # TRUE, or FALSE and counted
agg$records(); agg$dropped_count()
agg$query(log_query(...))               # unknown_level_error, invalid_query_error
agg$count_by_level(log_query(...))      # c(DEBUG = 0L, INFO = 3L, WARN = 1L, ERROR = 1L)
```

Base R has no JSON reader, so the file carries a small one for flat
objects: strings, integers of up to 18 digits and `true`/`false` are
accepted; `1.0`, `1e3`, `null`, nested values and anything after the object
make the line unparseable. Timestamps are doubles, exact up to 2^53.

## Usage

```r
source("load_all.R")
clock_env <- new.env(); clock_env$now <- 1000
clock <- function() clock_env$now
logs <- Aggregator$new()
sink <- function(service, line) logs$ingest(service, line)
orders <- ServiceLogger$new("orders", "json", clock, sink)
payments <- ServiceLogger$new("payments", "kv", clock, sink)

orders$log("INFO", "order created", list(order_id = "42"))
clock_env$now <- 1010
payments$log("ERROR", "card declined", list(order_id = "42"))
logs$ingest("payments", "not a log line")

hits <- logs$query(log_query(min_level = "WARN", fields = list(order_id = "42")))
c(hits[[1]]$service, hits[[1]]$message, logs$dropped_count())
#> [1] "payments"      "card declined" "1"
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

`logaggregation.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/logaggregation/logaggregation.R
```
