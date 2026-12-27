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

- `new ServiceLogger({ service, format: 'json' | 'kv', clock, sink })` writes one line per
  `log(level, message, fields)`: `ts`, `level`, `msg`, then the fields sorted
  by key. `sink(service, line)` is usually `Aggregator.ingest`.
- `Aggregator.ingest(service, line)` trims the line, picks the parser (`{`
  means JSON, anything else `key=value`) and stores a `LogRecord(timestampMs,
  service, level, message, fields)`. The service comes from the shipper, not
  from the line. A line that breaks any rule is dropped and counted; `ingest`
  never raises.
- `query({ service, minLevel, fromTs, toTs, fields })` ANDs every part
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

Module `microservices/logaggregation/log-aggregation.js`.

| Export | Meaning |
|---|---|
| `LOG_LEVELS` | `['DEBUG', 'INFO', 'WARN', 'ERROR']`, the index is the rank; `parseLevel(text)` |
| `LogRecord` | Frozen `{ timestampMs, service, level, message, fields }` |
| `parseLine(service, line)` | Record or `null`; also `parseJsonLine`, `parseKeyValueLine` |
| `formatJsonLine(ts, level, message, fields)` / `formatKeyValueLine(...)` | The two line formats |
| `new ServiceLogger({ service, format, clock, sink })` | `log(level, message, fields = {}) -> line`; `format` is `'json'` or `'kv'` |
| `LogQuery` | Plain object `{ service, minLevel, fromTs, toTs, fields }`, every key optional |
| `new Aggregator()` | `ingest(service, line) -> boolean`, `records()`, `droppedCount()`, `query(q)`, `countByLevel(q)` |

`query` throws `RangeError` for an unknown `minLevel` or `fromTs > toTs`.
JSON numbers are checked against their source text (the `JSON.parse` reviver's
`context.source`, Node 21+), so `1.0`, `1e3` and integers with more than 18
digits are rejected instead of being silently rounded.

## Usage

```js
import { Aggregator, ServiceLogger } from './microservices/logaggregation/log-aggregation.js';

const clock = { now: 1000 };
const logs = new Aggregator();
const sink = (service, line) => logs.ingest(service, line);
const orders = new ServiceLogger({ service: 'orders', format: 'json', clock: () => clock.now, sink });
const payments = new ServiceLogger({ service: 'payments', format: 'kv', clock: () => clock.now, sink });

orders.log('INFO', 'order created', { order_id: '42' });
clock.now = 1010;
payments.log('ERROR', 'card declined', { order_id: '42' });
logs.ingest('payments', 'not a log line');

logs.query({ minLevel: 'WARN', fields: { order_id: '42' } }); // [payments ERROR "card declined"]
logs.droppedCount();          // 1
logs.countByLevel().INFO;     // 1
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

`log-aggregation.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/logaggregation/log-aggregation.js
```
