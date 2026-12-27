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

- `ServiceLogger(service, "json" | "kv", clock, sink)` writes one line per
  `log(level, message, fields)`: `ts`, `level`, `msg`, then the fields sorted
  by key. `sink(service, line)` is usually `Aggregator.ingest`.
- `Aggregator.ingest(service, line)` trims the line, picks the parser (`{`
  means JSON, anything else `key=value`) and stores a `LogRecord(timestamp_ms,
  service, level, message, fields)`. The service comes from the shipper, not
  from the line. A line that breaks any rule is dropped and counted; `ingest`
  never raises.
- `query(LogQuery(service, min_level, from_ts, to_ts, fields))` ANDs every part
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

| Member | Meaning |
|---|---|
| `LogLevel` | `DEBUG < INFO < WARN < ERROR` (`IntEnum`); `LogLevel.parse(text)` |
| `LogRecord(timestamp_ms, service, level, message, fields)` | Frozen dataclass |
| `parse_line(service, line)` | Record or `None`; also `parse_json_line`, `parse_key_value_line` |
| `format_json_line(ts, level, message, fields)` / `format_key_value_line(...)` | The two line formats |
| `ServiceLogger(service, fmt, clock, sink)` | `log(level, message, fields=None) -> line` |
| `LogQuery(service, min_level, from_ts, to_ts, fields)` | Every part optional |
| `Aggregator()` | `ingest(service, line) -> bool`, `records()`, `dropped_count()`, `query(q)`, `count_by_level(q)` |

`query` raises `ValueError` for an unknown `min_level` or `from_ts > to_ts`.

## Usage

```python
from microservices.logaggregation import Aggregator, LogLevel, LogQuery, ServiceLogger

now = [1000]
logs = Aggregator()
orders = ServiceLogger("orders", "json", lambda: now[0], logs.ingest)
payments = ServiceLogger("payments", "kv", lambda: now[0], logs.ingest)

orders.log("INFO", "order created", {"order_id": "42"})
now[0] = 1010
payments.log("ERROR", "card declined", {"order_id": "42"})
logs.ingest("payments", "not a log line")

hits = logs.query(LogQuery(min_level="WARN", fields={"order_id": "42"}))
assert [(r.service, r.message) for r in hits] == [("payments", "card declined")]
assert logs.dropped_count() == 1
assert logs.count_by_level()[LogLevel.INFO] == 1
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

The `main()` at the end of [log_aggregation.py](log_aggregation.py) is a
runnable demo (two services log in different formats; the aggregator parses
both and answers queries); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.logaggregation.log_aggregation
```
