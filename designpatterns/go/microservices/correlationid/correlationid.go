// Package correlationid ties together everything one request caused, in
// every service, with one id.
//
// A CorrelationMiddleware wraps each service's handler. For every incoming
// request it
//
//  1. reads X-Correlation-ID (header names are case-insensitive) and keeps it
//     if it is valid, or makes a new one with the injected generator;
//  2. stores it in a RequestContext handed to the handler;
//  3. adds it to every log line the handler writes through that context;
//  4. adds it to every downstream request made through that context; and
//  5. echoes it in the response.
//
// An incoming id that is empty, longer than 64 characters or contains other
// characters than [A-Za-z0-9._-] is replaced (and a WARN line says so):
// copying attacker-controlled text into headers and logs invites header and
// log injection.
//
// Log lines use the layout of the logaggregation lesson, so an aggregator can
// parse them. Behaviour matches fixtures/regression/correlationid.json.
//
// Go note: production code usually keeps the id in a context.Context so that
// library code can read it. This lesson passes a *RequestContext explicitly,
// which is easier to follow and to test.
//
// Author: Animesh Kumar Dubey
package correlationid

import (
	"bytes"
	"errors"
	"fmt"
	"sort"
	"strconv"
	"strings"
	"sync"
	"unicode"
)

// CorrelationHeader carries the id between services.
const CorrelationHeader = "X-Correlation-ID"

// maxIDLength bounds what a client can make every service log and echo.
const maxIDLength = 64

// ErrUnknownLevel is returned by RequestContext.Log for a level other than
// DEBUG, INFO, WARN and ERROR (in any case).
var ErrUnknownLevel = errors.New("correlationid: unknown log level")

// IsValidCorrelationID reports whether value has 1 to 64 characters, each a
// letter, digit, '.', '_' or '-'.
func IsValidCorrelationID(value string) bool {
	if len(value) == 0 || len(value) > maxIDLength {
		return false
	}
	for i := 0; i < len(value); i++ { // bytes: any non-ASCII byte is invalid anyway
		c := value[i]
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '.' || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

// SequentialIDs returns a deterministic generator of prefix+"1", prefix+"2",
// ... (use random UUIDs in production). Safe for concurrent use.
func SequentialIDs(prefix string) func() string {
	var mu sync.Mutex
	n := 0
	return func() string {
		mu.Lock()
		defer mu.Unlock()
		n++
		return prefix + strconv.Itoa(n)
	}
}

// findHeader looks name up case-insensitively.
func findHeader(headers map[string]string, name string) (string, bool) {
	for k, v := range headers {
		if strings.EqualFold(k, name) {
			return v, true
		}
	}
	return "", false
}

// withHeader returns a copy of headers with name set; differently-cased
// copies are dropped so the receiver sees exactly one value.
func withHeader(headers map[string]string, name, value string) map[string]string {
	out := make(map[string]string, len(headers)+1)
	for k, v := range headers {
		if !strings.EqualFold(k, name) {
			out[k] = v
		}
	}
	out[name] = value
	return out
}

// Request is a minimal in-process HTTP request.
type Request struct {
	Method  string
	Path    string
	Headers map[string]string
	Body    string
}

// Header returns the value of name (case-insensitive) and whether it is set.
func (r Request) Header(name string) (string, bool) { return findHeader(r.Headers, name) }

// Response is a minimal in-process HTTP response.
type Response struct {
	Status  int
	Headers map[string]string
	Body    string
}

// Header returns the value of name (case-insensitive) and whether it is set.
func (r Response) Header(name string) (string, bool) { return findHeader(r.Headers, name) }

// Handler is a wrapped service: request in, response out.
type Handler func(Request) Response

// ContextHandler is a service's own code, which also receives the
// per-request context.
type ContextHandler func(Request, *RequestContext) Response

// LogFormat selects the log line format.
type LogFormat string

// The two formats of the logaggregation lesson.
const (
	LogKV   LogFormat = "kv"
	LogJSON LogFormat = "json"
)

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

// FormatLogLine writes one line in format: ts, level, msg, then the fields
// sorted by key (the layout of the logaggregation lesson).
func FormatLogLine(format LogFormat, ts int64, level, message string, fields map[string]string) string {
	keys := make([]string, 0, len(fields))
	for k := range fields {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	if format == LogJSON {
		parts := []string{`"ts":` + strconv.FormatInt(ts, 10), `"level":` + jsonString(level), `"msg":` + jsonString(message)}
		for _, k := range keys {
			parts = append(parts, jsonString(k)+":"+jsonString(fields[k]))
		}
		return "{" + strings.Join(parts, ",") + "}"
	}
	parts := []string{"ts=" + strconv.FormatInt(ts, 10), "level=" + level, "msg=" + kvValue(message)}
	for _, k := range keys {
		parts = append(parts, k+"="+kvValue(fields[k]))
	}
	return strings.Join(parts, " ")
}

// RequestContext is the per-request state: the correlation id plus helpers
// that carry it along.
type RequestContext struct {
	correlationID string
	middleware    *CorrelationMiddleware
}

// CorrelationID is the id of this request.
func (c *RequestContext) CorrelationID() string { return c.correlationID }

// Service is the name of the service handling the request.
func (c *RequestContext) Service() string { return c.middleware.service }

// Log writes one line that always includes correlation_id. A correlation_id
// in fields is overwritten: the context is the single source of truth, so a
// stale id cannot leak into the logs. It returns ErrUnknownLevel for a level
// other than DEBUG, INFO, WARN and ERROR (any case).
func (c *RequestContext) Log(level, message string, fields map[string]string) error {
	upper := strings.ToUpper(level)
	switch upper {
	case "DEBUG", "INFO", "WARN", "ERROR":
	default:
		return fmt.Errorf("%w: %q", ErrUnknownLevel, level)
	}
	all := make(map[string]string, len(fields)+1)
	for k, v := range fields {
		all[k] = v
	}
	all["correlation_id"] = c.correlationID
	m := c.middleware
	m.sink(m.service, FormatLogLine(m.format, m.clock(), upper, message, all))
	return nil
}

// Outgoing returns a copy of request that carries this context's id.
func (c *RequestContext) Outgoing(request Request) Request {
	request.Headers = withHeader(request.Headers, CorrelationHeader, c.correlationID)
	return request
}

// Call calls another (wrapped) service with the id attached.
func (c *RequestContext) Call(downstream Handler, request Request) Response {
	return downstream(c.Outgoing(request))
}

// CorrelationMiddleware wraps handlers so every request has a correlation id
// end to end.
type CorrelationMiddleware struct {
	service     string
	idGenerator func() string
	clock       func() int64
	sink        func(service, line string)
	format      LogFormat
}

// NewCorrelationMiddleware creates the middleware for one service: idGenerator
// makes a new id when none (or a bad one) arrives, clock returns milliseconds
// for each line's ts, sink receives (service, line). An empty format means
// LogKV; any other unknown format panics, since it is a programming error
// found by the first test.
func NewCorrelationMiddleware(service string, idGenerator func() string, clock func() int64,
	sink func(service, line string), format LogFormat) *CorrelationMiddleware {
	switch format {
	case "":
		format = LogKV
	case LogKV, LogJSON:
	default:
		panic(fmt.Sprintf("correlationid: unknown log format %q", string(format)))
	}
	return &CorrelationMiddleware{service: service, idGenerator: idGenerator, clock: clock, sink: sink, format: format}
}

// ResolveID returns the incoming id if it is valid, else a new one; replaced
// reports that a header was present but invalid.
func (m *CorrelationMiddleware) ResolveID(request Request) (id string, replaced bool) {
	incoming, present := request.Header(CorrelationHeader)
	if present && IsValidCorrelationID(incoming) {
		return incoming, false
	}
	return m.idGenerator(), present
}

// Wrap turns handler(request, context) into a plain Handler.
func (m *CorrelationMiddleware) Wrap(handler ContextHandler) Handler {
	return func(request Request) Response {
		id, replaced := m.ResolveID(request)
		ctx := &RequestContext{correlationID: id, middleware: m}
		if replaced {
			// The bad value itself is not logged: it may contain CR/LF or forged fields.
			_ = ctx.Log("WARN", "invalid correlation id replaced", nil)
		}
		// The handler sees the id in its headers too, exactly once.
		response := handler(ctx.Outgoing(request), ctx)
		response.Headers = withHeader(response.Headers, CorrelationHeader, id)
		return response
	}
}
