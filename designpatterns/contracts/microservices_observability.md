# Contract: microservices observability (distributedtracing, logaggregation, correlationid)

This file states the exact behaviour of the three observability lessons in
`designpatterns/<lang>/microservices/`. The reference implementation is
`tools/reference/designpatterns_microservices_observability.py`; it writes
`designpatterns/fixtures/regression/{distributedtracing,logaggregation,correlationid}.json`.
When this text and a generated fixture disagree, the fixture wins.

Everything is in-process and deterministic: time is an injected clock that
returns integer milliseconds, and every id comes from an injected generator.
Names below are given in snake_case / PascalCase; each language uses its own
casing (`start_span` → `startSpan` in Java and Node.js, `StartSpan` in Go).

Shared fixture encoding (see CONTRIBUTING.md): integers only, `null` = returns
nothing (or "no value"), `"error"` = the operation must fail.

---

## 1. `distributedtracing`

**Scenario.** A checkout request enters a `gateway` service, which calls
`orders`, which calls `payments`. Every service owns a `Tracer`; the trace
context travels between them in the W3C `traceparent` HTTP header. Finished
spans go to one `SpanCollector`, from which the trace tree and its critical
path are rebuilt.

### Concepts and names

| Concept | Name | Notes |
|---|---|---|
| Header name | `TRACEPARENT_HEADER = "traceparent"` | looked up case-insensitively |
| Propagated context | `SpanContext(trace_id, span_id, sampled)` | immutable |
| Id source | `IdGenerator` with `next_trace_id()`, `next_span_id()` | interface |
| Deterministic ids | `SequentialIdGenerator` | trace ids `%032x` of 1, 2, ...; span ids `%016x` of 1, 2, ... (two independent counters) |
| Live span | `Span` | `set_attribute(key, value)`, `set_status(status)`, `end()`, `context()` |
| Finished span | `SpanData(trace_id, span_id, parent_id, name, service, start_ms, end_ms, status, attributes)` | immutable; `duration_ms() = end_ms - start_ms`; `parent_id` is null for a root |
| Status | `SpanStatus`: `UNSET`, `OK`, `ERROR` | a new span is `UNSET` |
| Tracer | `Tracer(service, clock, ids, collector)` | `start_span(name, parent=null)`, `start_span_from_headers(name, headers)` |
| Collector | `SpanCollector` | `export(span_data)`, `spans()` (arrival order), `trace(trace_id)` (arrival order), `trace_ids()` (first-seen order) |
| Header codec | `format_traceparent(ctx)`, `parse_traceparent(text)` | parse returns null when invalid |
| Propagation | `inject(ctx, headers)`, `extract(headers)` | inject sets `traceparent` (replacing any differently-cased copy) and returns the headers; extract returns a context or null |
| Tree | `build_trace(spans)` → `TraceTree` of `TraceNode(span, children, duration_ms)` | `roots()`, `render()`, `critical_path()` |

### Rules

* `start_span(name, parent)`: with a parent context the span joins its trace
  (`trace_id` copied, `parent_id = parent.span_id`, `sampled` copied); without
  one it starts a new trace (`ids.next_trace_id()`, `parent_id = null`,
  `sampled = true`). The span id is always `ids.next_span_id()`; the trace id
  is drawn before the span id. `start_ms = clock()`.
* `start_span_from_headers(name, headers)` = `start_span(name, extract(headers))`:
  a missing or invalid header starts a **new trace** (it never fails).
* `end()`: sets `end_ms = clock()`, returns the `SpanData` and exports it to
  the collector **only if the span is sampled** (an unsampled span still
  propagates its context). Ending twice is an error.
* `set_attribute` and `set_status` on an ended span are errors; a status other
  than `UNSET`, `OK`, `ERROR` is an error. Attribute keys and values are strings;
  setting a key again replaces the value.
* `format_traceparent(ctx)` = `"00-" + trace_id + "-" + span_id + "-" + flags`,
  flags `"01"` when sampled, else `"00"`.
* `parse_traceparent(text)` accepts only version `00`: exactly 55 characters,
  four `-`-separated parts of lengths 2, 32, 16 and 2, every character in
  `[0-9a-f]` (upper case is invalid), version `"00"`, trace id not all zeros,
  span id not all zeros. `sampled` = bit 0 of the flags byte (so `"03"` is
  sampled and is re-formatted as `"01"`). No whitespace trimming. Anything else
  (other versions, `ff`, extra parts) is invalid → null.
* `build_trace(spans)`: errors for an empty list, spans from more than one
  trace, a duplicated span id, or a cycle (a span that cannot be reached from a
  root). A span whose `parent_id` is null **or not among the given spans** is a
  root (an orphan, e.g. its parent's service never reported). Roots and every
  child list are ordered by `start_ms`, then `span_id`.
* `render()`: pre-order over every root in order; one line per span:
  `"  " * depth + service + ":" + name + " " + duration + "ms"`, plus `" ERROR"`
  when the status is `ERROR`.
* `critical_path()`: starts at the first root; repeatedly moves to the child
  with the greatest `end_ms` (tie: the earlier child in the ordered list) until
  a leaf. Returns the nodes; fixtures list them as `"service:name"`.

### Fixture `distributedtracing.json`

* `traceparent`: `[{name, header, expected}]`, `expected` =
  `format_traceparent(parse_traceparent(header))` or `null` when invalid.
* `scripts`: `[{name, ops, expected}]`, one fresh world per case: one manual
  clock starting at 0, one `SequentialIdGenerator`, one `SpanCollector`, and one
  `Tracer` per service name (all sharing them). Spans are named by handles.

  | Op | Effect | Result |
  |---|---|---|
  | `["advance", ms]` | clock += ms | `null` |
  | `["start", h, service, name, parent_h \| null]` | `start_span(name, parent_h's context)` | new span's `traceparent` |
  | `["start_via_header", h, service, name, parent_h]` | `inject(parent ctx, {})`, then `start_span_from_headers` on the service's tracer | new span's `traceparent` |
  | `["start_from_header", h, service, name, header \| null]` | headers `{"traceparent": header}` (or `{}` for null) | new span's `traceparent` |
  | `["attr", h, key, value]` | `set_attribute` | `null` / `"error"` |
  | `["status", h, status]` | `set_status` | `null` / `"error"` |
  | `["end", h]` | `end()` | `null` / `"error"` |
  | `["collected"]` | collector `spans()` | list of `"<span_id> <parent_id or -> <service>:<name> <start>..<end> <STATUS>"` plus `" k=v"` per attribute, sorted by key |
  | `["tree", h]` | `build_trace(collector.trace(h's trace id)).render()` | lines |
  | `["critical_path", h]` | same tree, `critical_path()` | `["service:name", ...]` |

* `trees`: `[{name, spans, expected}]` with `spans` as
  `{trace_id, span_id, parent_id, name, service, start_ms, end_ms, status}` and
  `expected` = `{"tree": render(), "critical_path": [...]}` or `"error"`.

---

## 2. `logaggregation`

**Scenario.** `orders` writes JSON lines, `payments` writes `key=value` text
lines, `gateway` writes either. An `Aggregator` collects every line, parses it
into one `LogRecord` shape, drops and counts lines it cannot parse, and answers
queries.

### Concepts and names

| Concept | Name |
|---|---|
| Levels | `LogLevel`: `DEBUG` < `INFO` < `WARN` < `ERROR` |
| One record | `LogRecord(timestamp_ms, service, level, message, fields)`; `fields` maps string → string |
| Parsers | `parse_line(service, line)` → record or null; `parse_json_line`, `parse_key_value_line` |
| Formatters | `format_json_line(ts, level, message, fields)`, `format_key_value_line(...)` |
| Emitter | `ServiceLogger(service, format, clock, sink)` with `log(level, message, fields)`; `format` is `"json"` or `"kv"`; `sink(service, line)` |
| Aggregator | `Aggregator` with `ingest(service, line)` → bool, `records()`, `dropped_count()`, `query(q)`, `count_by_level(q = all)` |
| Query | `LogQuery(service, min_level, from_ts, to_ts, fields)`, every part optional |

### Parsing

* The service comes from `ingest(service, line)` (the shipper knows which
  service it tails), not from the line.
* The line is trimmed of surrounding spaces, tabs, `\r`, `\n`. Empty → dropped.
  Starts with `{` → JSON; otherwise `key=value`.
* Reserved keys: `ts` (timestamp in ms), `level`, `msg`. Every other key goes
  to `fields`. A duplicated key keeps its last value.
* `level` is matched case-insensitively against the four levels and stored in
  upper case; anything else (e.g. `warning`) → dropped. Missing `ts`, `level` or
  `msg` → dropped.
* **JSON**: the line must be exactly one JSON object (whitespace around tokens
  allowed). Values may be strings, integers or `true`/`false`; `null`, numbers
  with a fraction or exponent, objects and arrays drop the line. An integer has
  at most 18 digits (so it fits a signed 64-bit integer everywhere); longer →
  dropped. `ts` must be a non-negative integer; `level` and `msg` must be
  strings. Field values become strings: an integer as written, booleans as
  `"true"` / `"false"`. Standard JSON string escapes are decoded.
* **key=value**: tokens are separated by one or more spaces. A token is
  `key=value`; the key matches `[A-Za-z_][A-Za-z0-9_.]*`. A value is either
  bare (every character up to the next space; it may not contain `"`; it may be
  empty) or double-quoted with the escapes `\"`, `\\`, `\n`, `\r` and `\uXXXX`
  (four hex digits, not a surrogate; any other escape, or a missing closing
  quote, drops the line; a quoted value must be followed by a space or the
  end). `ts` must be 1 to 18 digits.

### Formatting (used by emitters)

* `parse(format(x)) == x`, as long as the field names match the key pattern
  above and are not reserved.
* Both formats write `ts`, `level`, `msg`, then the fields sorted by key.
* A **control character** is one of U+0000 to U+001F, U+007F to U+009F, U+2028
  and U+2029. Written raw, some of them end a line for some reader of the log
  (carriage return, vertical tab, U+0085, U+2028) and fake a second entry;
  others (ESC, U+009B) let a value move the cursor or hide text in a terminal.
* JSON: `{"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}`; no
  spaces; every field value is a JSON string; escapes `"`→`\"`, `\`→`\\`,
  newline `\n`, `\r`, `\t`, other control characters `\uXXXX` (lower-case hex).
* key=value: `ts=1000 level=INFO msg="order created" order_id=42`; a value is
  quoted when it is empty or contains a space, `"`, `=`, `\` or a control
  character; inside quotes `\` → `\\`, `"` → `\"`, newline → `\n`, carriage
  return → `\r`, tab as it is, other control characters → `\uXXXX`.

### Queries

* All given parts must match (AND): `service` equal; `level >= min_level`;
  `from_ts <= ts` (inclusive); `ts < to_ts` (exclusive); every `fields` entry
  equal.
* Results are sorted by `timestamp_ms`, then by arrival order (a stable sort):
  lines that arrive late still appear in time order.
* An unknown `min_level` or `from_ts > to_ts` is an error.
* `count_by_level(q)` returns all four levels, zero included.

### Fixture `logaggregation.json`

* `parse`: `[{name, service, line, expected}]`, `expected` =
  `{ts, service, level, message, fields}` or `null`.
* `format`: `[{name, ts, level, message, fields, json, kv}]`, the expected line
  of each formatter.
* `cases`: `[{name, lines: [[service, line], ...], expected_dropped,
  expected_counts, queries: [{query, expected}]}]`; `query` uses the keys
  `service`, `min_level`, `from_ts`, `to_ts`, `fields` (absent = not filtered);
  `expected` is a list of `"<ts> <service> <LEVEL> <message>"` or `"error"`.

---

## 3. `correlationid`

**Scenario.** One id flows through `gateway` → `orders` → `payments`. Each
service is wrapped by a `CorrelationMiddleware`; handlers log through their
`RequestContext` and call downstream services through it.

### Concepts and names

| Concept | Name |
|---|---|
| Header | `CORRELATION_HEADER = "X-Correlation-ID"`, looked up case-insensitively |
| Validation | `is_valid_correlation_id(value)`: 1 to 64 characters, each in `[A-Za-z0-9._-]` |
| Ids | `sequential_ids(prefix)` → generator of `prefix + "1"`, `prefix + "2"`, ... |
| Messages | `Request(method, path, headers, body)`, `Response(status, headers, body)` |
| Per-request state | `RequestContext` with `correlation_id`, `service`, `log(level, message, fields)`, `outgoing(request)`, `call(downstream, request)` |
| Middleware | `CorrelationMiddleware(service, id_generator, clock, sink, log_format = "kv")`, `wrap(handler)`; the inner handler takes `(request, context)` |

### Rules

* Incoming valid id → reused unchanged. Missing → `id_generator()`. Present but
  invalid (empty, longer than 64, any other character, e.g. a space or CR/LF
  that could forge headers or log lines) → replaced by `id_generator()` and one
  `WARN` line `invalid correlation id replaced` is logged first; the bad value
  itself is never logged or echoed.
* `log(level, message, fields)` emits one line to `sink(service, line)` in the
  middleware's format, with the same layout as `logaggregation`'s formatters:
  `ts`, `level`, `msg`, then the fields (always including `correlation_id`)
  sorted by key. A `correlation_id` passed in `fields` is overwritten by the
  context's id. Unknown level → error.
* `outgoing(request)` returns a copy with `X-Correlation-ID` set to the context's
  id (any differently-cased copy removed); `call(downstream, request)` calls
  `downstream(outgoing(request))`.
* The response always carries `X-Correlation-ID` = the context's id, replacing
  whatever the handler set.

### Fixture `correlationid.json`

* `validation`: `[{name, value, expected}]` with a boolean.
* `requests`: `[{name, headers, expected: {response_header, status, logs}}]`.
  The world: constant clock `1000`; generators `sequential_ids("gw-")`,
  `sequential_ids("ord-")`, `sequential_ids("pay-")`; `gateway` logs JSON,
  `orders` and `payments` log key=value; `logs` are `"<service>|<line>"` in
  emission order.
  * gateway: log INFO `request received` `{path}`; `call(orders, POST /orders)`;
    log INFO `request completed` `{status}`; return orders' status and body.
  * orders: log INFO `creating order` `{order_id: "42"}`;
    `call(payments, POST /payments)`; return `201`, body `order 42`.
  * payments: log INFO `payment captured` `{amount_cents: "1999"}`; return `200`, body `paid`.
