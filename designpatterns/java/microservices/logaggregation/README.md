# Log Aggregation

**Collect the logs of every service in one place, in one shape, and query
them.** Services write structured lines in their own format; an aggregator
parses them into one record type, counts what it cannot parse, and answers
questions such as "every WARN or worse from payments between 10:00 and 10:05".

Behaviour matches `fixtures/regression/logaggregation.json`; the exact grammar
is in `designpatterns/contracts/microservices_observability.md`.

## How to run

`Aggregator.java` has a `main` that runs this lesson on a small example and prints one line per step: two services log in different formats (JSON and key=value), the aggregator parses both into one record shape, counts lines it cannot parse instead of failing, and answers queries by service, level, time range and field. An unknown level name is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.logaggregation.Aggregator
# or without make:
mvn -q compile && java -cp target/classes microservices.logaggregation.Aggregator
```

## How it works

```text
orders   {"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}  ─┐
payments ts=1010 level=ERROR msg="card declined" order_id=42               ─┼─> Aggregator ─> query(...)
gateway  garbage line                                                       ─┘     (dropped: 1)
```

- `new ServiceLogger(service, Format.JSON | Format.KV, clock, sink)` writes one line per
  `log(level, message, fields)`: `ts`, `level`, `msg`, then the fields sorted
  by key. `sink(service, line)` is usually `Aggregator.ingest`.
- `Aggregator.ingest(service, line)` trims the line, picks the parser (`{`
  means JSON, anything else `key=value`) and stores a `LogRecord(timestampMs,
  service, level, message, fields)`. The service comes from the shipper, not
  from the line. A line that breaks any rule is dropped and counted; `ingest`
  never raises.
- `query(new LogQuery(service, minLevel, fromTs, toTs, fields))` ANDs every part
  that is set. `fromTs` is inclusive and `toTs` exclusive. Results are sorted
  by timestamp, then by arrival order, so a line that arrived late still lands
  in the right place.
- `countByLevel(query)` returns all four levels, zero included.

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

Package `microservices.logaggregation`.

| Member | Meaning |
|---|---|
| `LogLevel` | `DEBUG < INFO < WARN < ERROR` (enum order); `LogLevel.parse(text)` |
| `LogRecord(timestampMs, service, level, message, fields)` | Record |
| `LogLines` | `parseLine(service, line) -> Optional`, `parseJsonLine`, `parseKeyValueLine`, `formatJsonLine(ts, level, message, fields)`, `formatKeyValueLine(...)` |
| `ServiceLogger(service, Format, clock, sink)` | `log(level, message, fields) -> line`; `Format.JSON` or `Format.KV` |
| `LogQuery(service, minLevel, fromTs, toTs, fields)` | Record, `null` = not filtered; `LogQuery.all().withService(..).withMinLevel(..).withTimeRange(..).withField(..)` |
| `Aggregator()` | `ingest(service, line) -> boolean`, `records()`, `droppedCount()`, `query(q)`, `countByLevel(q)` |

`query` throws `IllegalArgumentException` for an unknown minimum level or
`fromTs > toTs`.

## Usage

```java
long[] now = {1000};
Aggregator logs = new Aggregator();
ServiceLogger orders = new ServiceLogger("orders", ServiceLogger.Format.JSON, () -> now[0], logs::ingest);
ServiceLogger payments = new ServiceLogger("payments", ServiceLogger.Format.KV, () -> now[0], logs::ingest);

orders.log(LogLevel.INFO, "order created", Map.of("order_id", "42"));
now[0] = 1010;
payments.log(LogLevel.ERROR, "card declined", Map.of("order_id", "42"));
logs.ingest("payments", "not a log line");

List<LogRecord> hits = logs.query(LogQuery.all().withMinLevel(LogLevel.WARN).withField("order_id", "42"));
// one record: payments ERROR "card declined"
long dropped = logs.droppedCount();                  // 1
long infos = logs.countByLevel().get(LogLevel.INFO); // 1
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
