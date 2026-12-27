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

- `NewServiceLogger(service, FormatJSON | FormatKV, clock, sink)` writes one line per
  `Log(level, message, fields)`: `ts`, `level`, `msg`, then the fields sorted
  by key. `sink(service, line)` is usually `Aggregator.Ingest`.
- `Aggregator.Ingest(service, line)` trims the line, picks the parser (`{`
  means JSON, anything else `key=value`) and stores a `LogRecord(TimestampMs,
  service, level, message, fields)`. The service comes from the shipper, not
  from the line. A line that breaks any rule is dropped and counted; `Ingest`
  never raises.
- `Query(LogQuery{Service, MinLevel, FromTs, ToTs, Fields})` ANDs every part
  that is set. `FromTs` is inclusive and `ToTs` exclusive. Results are sorted
  by timestamp, then by arrival order, so a line that arrived late still lands
  in the right place.
- `CountByLevel(query)` returns all four levels, zero included.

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

Package `tutorials/designpatterns/microservices/logaggregation`.

```go
type LogLevel int                 // LevelDebug < LevelInfo < LevelWarn < LevelError; String() "WARN"
func ParseLevel(text string) (LogLevel, error) // case-insensitive; ErrUnknownLevel

type LogRecord struct{ TimestampMs int64; Service string; Level LogLevel; Message string; Fields map[string]string }

func ParseLine(service, line string) (LogRecord, bool) // also ParseJSONLine, ParseKeyValueLine
func FormatJSONLine(ts int64, level LogLevel, message string, fields map[string]string) string
func FormatKeyValueLine(ts int64, level LogLevel, message string, fields map[string]string) string

func NewServiceLogger(service string, format Format, clock func() int64, sink Sink) (*ServiceLogger, error)
func (l *ServiceLogger) Log(level LogLevel, message string, fields map[string]string) string // FormatJSON or FormatKV

type LogQuery struct{ Service, MinLevel string; FromTs, ToTs *int64; Fields map[string]string } // zero = not filtered
func Ms(ms int64) *int64           // helper for FromTs and ToTs

func NewAggregator() *Aggregator
func (a *Aggregator) Ingest(service, line string) bool
func (a *Aggregator) Records() []LogRecord
func (a *Aggregator) DroppedCount() int
func (a *Aggregator) Query(q LogQuery) ([]LogRecord, error)            // ErrUnknownLevel, ErrInvalidQuery
func (a *Aggregator) CountByLevel(q LogQuery) (map[LogLevel]int, error)
```

JSON lines are decoded with `json.Decoder.UseNumber`, so every number keeps
its source text: `1.0`, `1e3` and integers with more than 18 digits are
rejected instead of being rounded through `float64`.

## Usage

```go
now := int64(1000)
clock := func() int64 { return now }
logs := logaggregation.NewAggregator()
sink := func(service, line string) { logs.Ingest(service, line) }
orders, _ := logaggregation.NewServiceLogger("orders", logaggregation.FormatJSON, clock, sink)
payments, _ := logaggregation.NewServiceLogger("payments", logaggregation.FormatKV, clock, sink)

orders.Log(logaggregation.LevelInfo, "order created", map[string]string{"order_id": "42"})
now = 1010
payments.Log(logaggregation.LevelError, "card declined", map[string]string{"order_id": "42"})
logs.Ingest("payments", "not a log line")

hits, _ := logs.Query(logaggregation.LogQuery{MinLevel: "WARN", Fields: map[string]string{"order_id": "42"}})
fmt.Println(hits[0].Service, hits[0].Message, logs.DroppedCount()) // payments card declined 1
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

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/logaggregation/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
