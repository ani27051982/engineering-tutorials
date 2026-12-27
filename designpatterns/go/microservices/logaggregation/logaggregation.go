// Package logaggregation collects the logs of every service in one
// searchable place.
//
// Each service writes structured lines in its own format. This lesson has two:
//
//	JSON lines:     {"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}
//	key=value text: ts=1000 level=INFO msg="order created" order_id=42
//
// The Aggregator receives every line together with the name of the service
// that wrote it (a log shipper knows which container it tails), parses both
// formats into one LogRecord shape, drops and counts lines it cannot parse,
// and answers queries by service, minimum level, time range and field values.
// Results are sorted by timestamp, then by arrival order, so a line that
// arrives late still shows up in the right place.
//
// Behaviour matches fixtures/regression/logaggregation.json; the exact grammar
// is in designpatterns/contracts/microservices_observability.md.
//
// Author: Animesh Kumar Dubey
package logaggregation

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"unicode"
	"unicode/utf16"
)

// LogLevel is a severity; the order of the constants is the order of
// severity, so level >= LevelWarn just works.
type LogLevel int

// The four levels, least severe first.
const (
	LevelDebug LogLevel = iota
	LevelInfo
	LevelWarn
	LevelError
)

// Levels lists every level, least severe first.
var Levels = []LogLevel{LevelDebug, LevelInfo, LevelWarn, LevelError}

var levelNames = [...]string{"DEBUG", "INFO", "WARN", "ERROR"}

// String returns the upper-case name, e.g. "WARN".
func (l LogLevel) String() string {
	if l < LevelDebug || l > LevelError {
		return fmt.Sprintf("LogLevel(%d)", int(l))
	}
	return levelNames[l]
}

// ErrUnknownLevel is returned for a level name other than DEBUG, INFO, WARN
// and ERROR (in any case).
var ErrUnknownLevel = errors.New("logaggregation: unknown log level")

// ErrInvalidQuery is returned by Query for a time range that ends before it
// starts.
var ErrInvalidQuery = errors.New("logaggregation: invalid query")

// ParseLevel looks a level up case-insensitively.
func ParseLevel(text string) (LogLevel, error) {
	upper := strings.ToUpper(text)
	for i, name := range levelNames {
		if name == upper {
			return LogLevel(i), nil
		}
	}
	return 0, fmt.Errorf("%w: %q", ErrUnknownLevel, text)
}

// LogRecord is the one shape every line is parsed into. Fields holds every
// key except ts, level and msg, with string values.
type LogRecord struct {
	TimestampMs int64
	Service     string
	Level       LogLevel
	Message     string
	Fields      map[string]string
}

var (
	keyPattern     = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_.]*$`)
	tsPattern      = regexp.MustCompile(`^[0-9]{1,18}$`)
	integerPattern = regexp.MustCompile(`^-?(0|[1-9][0-9]*)$`)
)

// maxIntDigits keeps every integer inside a signed 64-bit range in every
// language of the repo.
const maxIntDigits = 18

func toRecord(service string, values map[string]string) (LogRecord, bool) {
	ts, okTs := values["ts"]
	levelText, okLevel := values["level"]
	msg, okMsg := values["msg"]
	if !okTs || !okLevel || !okMsg || !tsPattern.MatchString(ts) {
		return LogRecord{}, false
	}
	level, err := ParseLevel(levelText)
	if err != nil {
		return LogRecord{}, false
	}
	millis, _ := strconv.ParseInt(ts, 10, 64) // at most 18 digits: always fits
	fields := map[string]string{}
	for k, v := range values {
		if k != "ts" && k != "level" && k != "msg" {
			fields[k] = v
		}
	}
	return LogRecord{TimestampMs: millis, Service: service, Level: level, Message: msg, Fields: fields}, true
}

// ParseJSONLine parses one JSON object line. It reports false if the line
// breaks any rule of the contract: values must be strings, integers (at most
// 18 digits) or booleans; ts an integer; level and msg strings.
func ParseJSONLine(service, line string) (LogRecord, bool) {
	src := strings.NewReader(line)
	dec := json.NewDecoder(src)
	// UseNumber keeps each number's source text, so 1.0 and 1e3 can be
	// rejected and big integers keep every digit.
	dec.UseNumber()
	var obj map[string]any
	if err := dec.Decode(&obj); err != nil || obj == nil {
		return LogRecord{}, false // not JSON, not an object, or the literal null
	}
	rest, _ := io.ReadAll(io.MultiReader(dec.Buffered(), src))
	if strings.Trim(string(rest), " \t\r\n") != "" {
		return LogRecord{}, false // anything after the object: a second value or garbage
	}
	values := map[string]string{}
	kinds := map[string]string{}
	for k, v := range obj {
		switch value := v.(type) {
		case string:
			values[k], kinds[k] = value, "str"
		case bool:
			values[k], kinds[k] = strconv.FormatBool(value), "bool"
		case json.Number:
			text := value.String()
			if !integerPattern.MatchString(text) || len(strings.TrimPrefix(text, "-")) > maxIntDigits {
				return LogRecord{}, false
			}
			values[k], kinds[k] = text, "int"
		default: // null, object, array
			return LogRecord{}, false
		}
	}
	// "ts":"1000" is a string, not a timestamp; "msg":42 is not a message.
	for key, kind := range map[string]string{"ts": "int", "level": "str", "msg": "str"} {
		if got, ok := kinds[key]; ok && got != kind {
			return LogRecord{}, false
		}
	}
	return toRecord(service, values)
}

// ParseKeyValueLine parses key=value tokens separated by spaces. A value is
// bare (up to the next space, no '"') or double-quoted with the escapes \",
// \\, \n, \r and \uXXXX. It reports false on any syntax error.
func ParseKeyValueLine(service, line string) (LogRecord, bool) {
	values := map[string]string{}
	i, n := 0, len(line) // byte indices: every delimiter is ASCII, so UTF-8 is safe
	for i < n {
		if line[i] == ' ' {
			i++
			continue
		}
		eq := strings.IndexByte(line[i:], '=')
		space := strings.IndexByte(line[i:], ' ')
		if eq == -1 || (space != -1 && space < eq) {
			return LogRecord{}, false // a token without '='
		}
		key := line[i : i+eq]
		if !keyPattern.MatchString(key) {
			return LogRecord{}, false
		}
		i += eq + 1
		if i < n && line[i] == '"' {
			var b strings.Builder
			i++
			for {
				if i >= n {
					return LogRecord{}, false // missing closing quote
				}
				ch := line[i]
				if ch == '"' {
					i++
					break
				}
				if ch == '\\' {
					if i+1 >= n {
						return LogRecord{}, false
					}
					switch line[i+1] {
					case '"', '\\':
						b.WriteByte(line[i+1])
					case 'n':
						b.WriteByte('\n')
					case 'r':
						b.WriteByte('\r')
					case 'u':
						if i+6 > n {
							return LogRecord{}, false
						}
						code, err := strconv.ParseUint(line[i+2:i+6], 16, 32) // no sign, no "_"
						if err != nil || utf16.IsSurrogate(rune(code)) {
							return LogRecord{}, false
						}
						b.WriteRune(rune(code))
						i += 4
					default:
						return LogRecord{}, false
					}
					i += 2
					continue
				}
				b.WriteByte(ch)
				i++
			}
			if i < n && line[i] != ' ' {
				return LogRecord{}, false // msg="a"b is ambiguous: refuse it
			}
			values[key] = b.String()
		} else {
			end := strings.IndexByte(line[i:], ' ')
			if end == -1 {
				end = n - i
			}
			value := line[i : i+end]
			if strings.ContainsRune(value, '"') {
				return LogRecord{}, false
			}
			values[key] = value
			i += end
		}
	}
	return toRecord(service, values)
}

// ParseLine trims spaces, tabs, CR and LF, detects the format ('{' means
// JSON) and parses. It reports false for an unparseable or empty line.
func ParseLine(service, line string) (LogRecord, bool) {
	line = strings.Trim(line, " \t\r\n")
	if line == "" {
		return LogRecord{}, false
	}
	if line[0] == '{' {
		return ParseJSONLine(service, line)
	}
	return ParseKeyValueLine(service, line)
}

func jsonString(text string) string {
	var b bytes.Buffer
	b.WriteByte('"')
	for _, r := range text {
		switch {
		case r == '"':
			b.WriteString(`\"`)
		case r == '\\':
			b.WriteString(`\\`)
		case r == '\n':
			b.WriteString(`\n`)
		case r == '\r':
			b.WriteString(`\r`)
		case r == '\t':
			b.WriteString(`\t`)
		case isControl(r):
			fmt.Fprintf(&b, `\u%04x`, r)
		default:
			b.WriteRune(r)
		}
	}
	b.WriteByte('"')
	return b.String()
}

// kvValue quotes only when a bare value would be misread by the parser.
func kvValue(text string) string {
	quote := text == ""
	var b strings.Builder
	b.WriteByte('"')
	for _, r := range text {
		quote = quote || strings.ContainsRune(` "=\`, r) || isControl(r)
		switch {
		case r == '"' || r == '\\':
			b.WriteByte('\\')
			b.WriteRune(r)
		case r == '\n':
			b.WriteString(`\n`)
		case r == '\r':
			b.WriteString(`\r`)
		case r != '\t' && isControl(r):
			fmt.Fprintf(&b, `\u%04x`, r)
		default:
			b.WriteRune(r)
		}
	}
	if !quote {
		return text
	}
	b.WriteByte('"')
	return b.String()
}

// isControl reports characters that end a line, or steer a terminal (ESC), for
// some reader of the log. U+2028 and U+2029 separate lines and paragraphs.
func isControl(r rune) bool { return unicode.IsControl(r) || r == '\u2028' || r == '\u2029' }

func sortedKeys(fields map[string]string) []string {
	keys := make([]string, 0, len(fields))
	for k := range fields {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}

// FormatJSONLine writes ts, level, msg, then the fields sorted by key, as one
// compact JSON object with string field values.
func FormatJSONLine(ts int64, level LogLevel, message string, fields map[string]string) string {
	parts := []string{
		`"ts":` + strconv.FormatInt(ts, 10), `"level":` + jsonString(level.String()), `"msg":` + jsonString(message),
	}
	for _, k := range sortedKeys(fields) {
		parts = append(parts, jsonString(k)+":"+jsonString(fields[k]))
	}
	return "{" + strings.Join(parts, ",") + "}"
}

// FormatKeyValueLine writes "ts=.. level=.. msg=..", then the fields sorted by
// key, quoting values where needed.
func FormatKeyValueLine(ts int64, level LogLevel, message string, fields map[string]string) string {
	parts := []string{"ts=" + strconv.FormatInt(ts, 10), "level=" + level.String(), "msg=" + kvValue(message)}
	for _, k := range sortedKeys(fields) {
		parts = append(parts, k+"="+kvValue(fields[k]))
	}
	return strings.Join(parts, " ")
}

// Format selects the line format a ServiceLogger writes.
type Format string

// The two formats.
const (
	FormatJSON Format = "json"
	FormatKV   Format = "kv"
)

// Sink receives (service, line); usually Aggregator.Ingest.
type Sink func(service, line string)

// ServiceLogger is what a service uses to write structured lines in its
// chosen format.
type ServiceLogger struct {
	service string
	format  Format
	clock   func() int64
	sink    Sink
}

// NewServiceLogger creates a logger; clock returns milliseconds. It returns
// an error for a format other than FormatJSON and FormatKV.
func NewServiceLogger(service string, format Format, clock func() int64, sink Sink) (*ServiceLogger, error) {
	if format != FormatJSON && format != FormatKV {
		return nil, fmt.Errorf("logaggregation: unknown log format %q", string(format))
	}
	return &ServiceLogger{service: service, format: format, clock: clock, sink: sink}, nil
}

// Log formats one line, hands it to the sink and returns it.
func (l *ServiceLogger) Log(level LogLevel, message string, fields map[string]string) string {
	var line string
	if l.format == FormatJSON {
		line = FormatJSONLine(l.clock(), level, message, fields)
	} else {
		line = FormatKeyValueLine(l.clock(), level, message, fields)
	}
	l.sink(l.service, line)
	return line
}

// LogQuery holds filters combined with AND; a zero part means "do not filter
// on this". FromTs is inclusive and ToTs exclusive, so adjacent windows never
// count a line twice. MinLevel is a level name so that an unknown name can be
// reported as an error, as in every other language of the repo.
type LogQuery struct {
	Service  string
	MinLevel string
	FromTs   *int64
	ToTs     *int64
	Fields   map[string]string
}

// Ms returns a pointer to ms, for LogQuery.FromTs and ToTs.
func Ms(ms int64) *int64 { return &ms }

// Aggregator collects lines from many services and answers queries. Safe for
// concurrent use: many shippers may call Ingest at once.
type Aggregator struct {
	mu      sync.Mutex
	records []LogRecord
	dropped int
}

// NewAggregator returns an empty aggregator.
func NewAggregator() *Aggregator { return &Aggregator{} }

// Ingest parses and stores one line. It returns false (and counts the line
// as dropped) when the line cannot be parsed; one malformed line must not
// stop the pipeline.
func (a *Aggregator) Ingest(service, line string) bool {
	record, ok := ParseLine(service, line)
	a.mu.Lock()
	defer a.mu.Unlock()
	if !ok {
		a.dropped++
		return false
	}
	a.records = append(a.records, record)
	return true
}

// Records returns every stored record, in arrival order.
func (a *Aggregator) Records() []LogRecord {
	a.mu.Lock()
	defer a.mu.Unlock()
	return append([]LogRecord(nil), a.records...)
}

// DroppedCount returns how many lines could not be parsed.
func (a *Aggregator) DroppedCount() int {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.dropped
}

// Query returns the matching records sorted by timestamp, then arrival order.
// It returns ErrUnknownLevel for an unknown MinLevel and ErrInvalidQuery when
// FromTs > ToTs.
func (a *Aggregator) Query(q LogQuery) ([]LogRecord, error) {
	minLevel := LevelDebug
	if q.MinLevel != "" {
		level, err := ParseLevel(q.MinLevel)
		if err != nil {
			return nil, err
		}
		minLevel = level
	}
	if q.FromTs != nil && q.ToTs != nil && *q.FromTs > *q.ToTs {
		return nil, fmt.Errorf("%w: from_ts %d is after to_ts %d", ErrInvalidQuery, *q.FromTs, *q.ToTs)
	}
	var hits []LogRecord
	for _, r := range a.Records() {
		if q.Service != "" && r.Service != q.Service ||
			r.Level < minLevel ||
			q.FromTs != nil && r.TimestampMs < *q.FromTs ||
			q.ToTs != nil && r.TimestampMs >= *q.ToTs ||
			!fieldsMatch(r.Fields, q.Fields) {
			continue
		}
		hits = append(hits, r)
	}
	// SliceStable keeps arrival order among equal timestamps.
	sort.SliceStable(hits, func(i, j int) bool { return hits[i].TimestampMs < hits[j].TimestampMs })
	return hits, nil
}

func fieldsMatch(have, want map[string]string) bool {
	for k, v := range want {
		if got, ok := have[k]; !ok || got != v {
			return false
		}
	}
	return true
}

// CountByLevel returns the number of matching records per level; every level
// is present, zero included.
func (a *Aggregator) CountByLevel(q LogQuery) (map[LogLevel]int, error) {
	hits, err := a.Query(q)
	if err != nil {
		return nil, err
	}
	counts := map[LogLevel]int{}
	for _, l := range Levels {
		counts[l] = 0
	}
	for _, r := range hits {
		counts[r.Level]++
	}
	return counts, nil
}
