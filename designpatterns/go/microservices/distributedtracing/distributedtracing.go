// Package distributedtracing follows one request through many services.
//
// Every unit of work is a span (trace id, span id, parent id, name, service,
// start and end time, attributes, status). All spans of one request share a
// trace id and each span points at its parent, so the spans form a tree.
// Services pass their position in that tree to each other in the W3C
// traceparent header: "00-<32 hex trace id>-<16 hex span id>-<2 hex flags>".
//
// Finished spans are exported to a SpanCollector; BuildTrace puts one trace
// back together as a tree, with durations and the critical path (the chain of
// calls that finished last).
//
// Time comes from an injected clock (integer milliseconds) and ids from an
// injected IDGenerator, so every test is deterministic. Behaviour matches
// fixtures/regression/distributedtracing.json; the exact rules are in
// designpatterns/contracts/microservices_observability.md.
//
// Author: Animesh Kumar Dubey
package distributedtracing

import (
	"errors"
	"fmt"
	"sort"
	"strconv"
	"strings"
	"sync"
)

// TraceparentHeader is the name of the W3C trace-context header. Header names
// are compared case-insensitively.
const TraceparentHeader = "traceparent"

// SpanStatus is the outcome of a span. A new span is StatusUnset.
type SpanStatus string

// The three statuses.
const (
	StatusUnset SpanStatus = "UNSET"
	StatusOK    SpanStatus = "OK"
	StatusError SpanStatus = "ERROR"
)

// Errors returned by this package.
var (
	// ErrSpanEnded is returned when an ended span is changed or ended again.
	ErrSpanEnded = errors.New("distributedtracing: span already ended")
	// ErrUnknownStatus is returned by SetStatus for anything but UNSET, OK, ERROR.
	ErrUnknownStatus = errors.New("distributedtracing: unknown span status")
	// ErrTrace is returned by BuildTrace when the spans do not form one trace.
	ErrTrace = errors.New("distributedtracing: spans do not form a trace")
)

// Clock returns the current time in milliseconds.
type Clock func() int64

// SpanContext is the part of a span that crosses process boundaries.
type SpanContext struct {
	TraceID string // 32 lower-case hex characters
	SpanID  string // 16 lower-case hex characters
	Sampled bool   // whether spans of this trace are recorded
}

// IDGenerator is the source of trace and span ids: random in production,
// sequential in tests.
type IDGenerator interface {
	// NextTraceID returns 32 lower-case hex characters, not all zero.
	NextTraceID() string
	// NextSpanID returns 16 lower-case hex characters, not all zero.
	NextSpanID() string
}

// SequentialIDGenerator makes deterministic ids: trace ids 1, 2, ... as 32 hex
// digits and span ids 1, 2, ... as 16, from two independent counters. It
// starts at 1 because an all-zero id is invalid in traceparent. Safe for
// concurrent use.
type SequentialIDGenerator struct {
	mu            sync.Mutex
	traces, spans uint64
}

// NewSequentialIDGenerator returns a generator whose first ids are 1.
func NewSequentialIDGenerator() *SequentialIDGenerator { return &SequentialIDGenerator{} }

// NextTraceID returns the next trace id.
func (g *SequentialIDGenerator) NextTraceID() string {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.traces++
	return fmt.Sprintf("%032x", g.traces)
}

// NextSpanID returns the next span id.
func (g *SequentialIDGenerator) NextSpanID() string {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.spans++
	return fmt.Sprintf("%016x", g.spans)
}

// SpanData is a finished span: what a collector stores. ParentID is "" for a
// root span. Treat it as immutable.
type SpanData struct {
	TraceID    string
	SpanID     string
	ParentID   string
	Name       string
	Service    string
	StartMs    int64
	EndMs      int64
	Status     SpanStatus
	Attributes map[string]string
}

// DurationMs is end minus start.
func (s SpanData) DurationMs() int64 { return s.EndMs - s.StartMs }

// SpanCollector is an in-memory stand-in for a tracing back end (Jaeger,
// Zipkin, Tempo...). Safe for concurrent use.
type SpanCollector struct {
	mu    sync.Mutex
	spans []SpanData
}

// NewSpanCollector returns an empty collector.
func NewSpanCollector() *SpanCollector { return &SpanCollector{} }

// Export receives one finished span.
func (c *SpanCollector) Export(span SpanData) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.spans = append(c.spans, span)
}

// Spans returns every span received, in arrival order (children usually
// arrive before their parents, because they end first).
func (c *SpanCollector) Spans() []SpanData {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]SpanData(nil), c.spans...)
}

// Trace returns the spans of one trace, in arrival order.
func (c *SpanCollector) Trace(traceID string) []SpanData {
	c.mu.Lock()
	defer c.mu.Unlock()
	var out []SpanData
	for _, s := range c.spans {
		if s.TraceID == traceID {
			out = append(out, s)
		}
	}
	return out
}

// TraceIDs returns the distinct trace ids in the order they were first seen.
func (c *SpanCollector) TraceIDs() []string {
	c.mu.Lock()
	defer c.mu.Unlock()
	seen := map[string]bool{}
	var out []string
	for _, s := range c.spans {
		if !seen[s.TraceID] {
			seen[s.TraceID] = true
			out = append(out, s.TraceID)
		}
	}
	return out
}

// Span is a span in progress. Create it with Tracer.StartSpan. Safe for
// concurrent use.
type Span struct {
	mu        sync.Mutex
	context   SpanContext
	parentID  string
	name      string
	service   string
	clock     Clock
	collector *SpanCollector
	startMs   int64
	ended     bool
	status    SpanStatus
	attrs     map[string]string
}

// Context returns what to propagate to a child or to another service.
func (s *Span) Context() SpanContext { return s.context }

// TraceID is the trace this span belongs to.
func (s *Span) TraceID() string { return s.context.TraceID }

// SpanID is this span's own id.
func (s *Span) SpanID() string { return s.context.SpanID }

// ParentID is the parent's span id, or "" for a root.
func (s *Span) ParentID() string { return s.parentID }

// Name is the operation name, e.g. "POST /orders".
func (s *Span) Name() string { return s.name }

// SetAttribute attaches key=value, replacing an earlier value. It fails with
// ErrSpanEnded once the span has ended.
func (s *Span) SetAttribute(key, value string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ended {
		return fmt.Errorf("%w: %q", ErrSpanEnded, s.name)
	}
	s.attrs[key] = value
	return nil
}

// SetStatus sets UNSET, OK or ERROR. It fails with ErrSpanEnded once ended
// and with ErrUnknownStatus for any other value.
func (s *Span) SetStatus(status SpanStatus) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ended {
		return fmt.Errorf("%w: %q", ErrSpanEnded, s.name)
	}
	switch status {
	case StatusUnset, StatusOK, StatusError:
		s.status = status
		return nil
	}
	return fmt.Errorf("%w: %q", ErrUnknownStatus, string(status))
}

// End finishes the span and exports it, unless the trace is not sampled. An
// unsampled span still exists and still propagates its context, so downstream
// services make the same decision; it is just never stored. Ending twice
// returns ErrSpanEnded.
func (s *Span) End() (SpanData, error) {
	s.mu.Lock()
	if s.ended {
		s.mu.Unlock()
		return SpanData{}, fmt.Errorf("%w: %q", ErrSpanEnded, s.name)
	}
	s.ended = true
	attrs := make(map[string]string, len(s.attrs))
	for k, v := range s.attrs {
		attrs[k] = v
	}
	data := SpanData{
		TraceID: s.context.TraceID, SpanID: s.context.SpanID, ParentID: s.parentID,
		Name: s.name, Service: s.service, StartMs: s.startMs, EndMs: s.clock(),
		Status: s.status, Attributes: attrs,
	}
	s.mu.Unlock()
	// Export outside the lock: the collector has its own.
	if s.context.Sampled {
		s.collector.Export(data)
	}
	return data, nil
}

// Tracer starts spans for one service.
type Tracer struct {
	service   string
	clock     Clock
	ids       IDGenerator
	collector *SpanCollector
}

// NewTracer creates a tracer for service; clock returns milliseconds.
func NewTracer(service string, clock Clock, ids IDGenerator, collector *SpanCollector) *Tracer {
	return &Tracer{service: service, clock: clock, ids: ids, collector: collector}
}

// StartSpan starts a child of parent, or the root of a new trace when parent
// is nil. The trace id (for a new trace) is drawn before the span id.
func (t *Tracer) StartSpan(name string, parent *SpanContext) *Span {
	var traceID, parentID string
	sampled := true
	if parent == nil {
		traceID = t.ids.NextTraceID()
	} else {
		traceID, parentID, sampled = parent.TraceID, parent.SpanID, parent.Sampled
	}
	return &Span{
		context:  SpanContext{TraceID: traceID, SpanID: t.ids.NextSpanID(), Sampled: sampled},
		parentID: parentID, name: name, service: t.service, clock: t.clock, collector: t.collector,
		startMs: t.clock(), status: StatusUnset, attrs: map[string]string{},
	}
}

// StartSpanFromHeaders continues the trace in headers; a missing or invalid
// traceparent starts a new trace. It never fails: a broken caller must not
// break this service.
func (t *Tracer) StartSpanFromHeaders(name string, headers map[string]string) *Span {
	if ctx, ok := Extract(headers); ok {
		return t.StartSpan(name, &ctx)
	}
	return t.StartSpan(name, nil)
}

// FormatTraceparent returns "00-<trace id>-<span id>-<flags>", flags "01"
// when sampled, else "00".
func FormatTraceparent(ctx SpanContext) string {
	flags := "00"
	if ctx.Sampled {
		flags = "01"
	}
	return "00-" + ctx.TraceID + "-" + ctx.SpanID + "-" + flags
}

func isLowerHex(s string) bool {
	for i := 0; i < len(s); i++ {
		c := s[i]
		if (c < '0' || c > '9') && (c < 'a' || c > 'f') {
			return false
		}
	}
	return true
}

// ParseTraceparent parses a version-00 header and reports whether it was
// valid. It is strict on purpose: upper-case hex, all-zero ids and unknown
// versions are rejected, so a garbled header starts a fresh trace instead of
// gluing unrelated requests together.
func ParseTraceparent(text string) (SpanContext, bool) {
	if len(text) != 55 {
		return SpanContext{}, false
	}
	parts := strings.Split(text, "-")
	if len(parts) != 4 || len(parts[0]) != 2 || len(parts[1]) != 32 || len(parts[2]) != 16 || len(parts[3]) != 2 {
		return SpanContext{}, false
	}
	for _, p := range parts {
		if !isLowerHex(p) {
			return SpanContext{}, false
		}
	}
	if parts[0] != "00" || parts[1] == strings.Repeat("0", 32) || parts[2] == strings.Repeat("0", 16) {
		return SpanContext{}, false
	}
	flags, _ := strconv.ParseUint(parts[3], 16, 8) // already checked to be two hex digits
	return SpanContext{TraceID: parts[1], SpanID: parts[2], Sampled: flags&1 == 1}, true
}

// Inject writes traceparent into headers, removing differently-cased copies so
// the receiver sees exactly one, and returns headers (a new map if nil).
func Inject(ctx SpanContext, headers map[string]string) map[string]string {
	if headers == nil {
		headers = map[string]string{}
	}
	for k := range headers {
		if strings.EqualFold(k, TraceparentHeader) {
			delete(headers, k)
		}
	}
	headers[TraceparentHeader] = FormatTraceparent(ctx)
	return headers
}

// Extract reads traceparent (the header name is case-insensitive) and reports
// whether a valid context was found.
func Extract(headers map[string]string) (SpanContext, bool) {
	for k, v := range headers {
		if strings.EqualFold(k, TraceparentHeader) {
			return ParseTraceparent(v)
		}
	}
	return SpanContext{}, false
}

// TraceNode is one span in a rebuilt trace, with its children in start order.
type TraceNode struct {
	Span     SpanData
	Children []*TraceNode
}

// DurationMs is the span's duration.
func (n *TraceNode) DurationMs() int64 { return n.Span.DurationMs() }

// TraceTree is a trace rebuilt from its spans. Build it with BuildTrace.
type TraceTree struct {
	roots []*TraceNode
}

// Roots returns the top-level nodes: the real root plus any orphans, in start
// order.
func (t *TraceTree) Roots() []*TraceNode { return append([]*TraceNode(nil), t.roots...) }

// Render returns a text waterfall, one line per span in pre-order:
// "service:name 12ms", two spaces per level, plus " ERROR" for failed spans.
func (t *TraceTree) Render() []string {
	var lines []string
	var walk func(n *TraceNode, depth int)
	walk = func(n *TraceNode, depth int) {
		line := fmt.Sprintf("%s%s:%s %dms", strings.Repeat("  ", depth), n.Span.Service, n.Span.Name, n.DurationMs())
		if n.Span.Status == StatusError {
			line += " ERROR"
		}
		lines = append(lines, line)
		for _, c := range n.Children {
			walk(c, depth+1)
		}
	}
	for _, r := range t.roots {
		walk(r, 0)
	}
	return lines
}

// CriticalPath starts at the first root and repeatedly follows the child that
// finished last, until a leaf. Of children that ran at the same time, that is
// the one the parent waited for. Children that ran one after another all took
// their share, and this simple path names only the last. Ties keep the earlier
// child.
func (t *TraceTree) CriticalPath() []*TraceNode {
	path := []*TraceNode{t.roots[0]}
	for n := t.roots[0]; len(n.Children) > 0; {
		best := n.Children[0]
		for _, c := range n.Children[1:] {
			if c.Span.EndMs > best.Span.EndMs {
				best = c
			}
		}
		path = append(path, best)
		n = best
	}
	return path
}

// byStart orders by start time, then span id; the id makes the order total
// so every language of the repo agrees.
func byStart(spans []SpanData) {
	sort.Slice(spans, func(i, j int) bool {
		if spans[i].StartMs != spans[j].StartMs {
			return spans[i].StartMs < spans[j].StartMs
		}
		return spans[i].SpanID < spans[j].SpanID
	})
}

// BuildTrace rebuilds the tree of one trace. A span whose parent is missing
// from spans becomes an extra root (its parent's service may simply not have
// reported). It returns an error wrapping ErrTrace for no spans, spans from
// several traces, a duplicated span id, or a cycle (spans not reachable from
// any root).
func BuildTrace(spans []SpanData) (*TraceTree, error) {
	if len(spans) == 0 {
		return nil, fmt.Errorf("%w: no spans", ErrTrace)
	}
	ids := map[string]bool{}
	for _, s := range spans {
		if s.TraceID != spans[0].TraceID {
			return nil, fmt.Errorf("%w: spans belong to more than one trace", ErrTrace)
		}
		if ids[s.SpanID] {
			return nil, fmt.Errorf("%w: duplicate span id %s", ErrTrace, s.SpanID)
		}
		ids[s.SpanID] = true
	}
	children := map[string][]SpanData{}
	var roots []SpanData
	for _, s := range spans {
		if s.ParentID != "" && ids[s.ParentID] {
			children[s.ParentID] = append(children[s.ParentID], s)
		} else {
			roots = append(roots, s)
		}
	}
	reached := 0
	var node func(s SpanData) *TraceNode
	node = func(s SpanData) *TraceNode {
		reached++
		kids := append([]SpanData(nil), children[s.SpanID]...)
		byStart(kids)
		n := &TraceNode{Span: s}
		for _, k := range kids {
			n.Children = append(n.Children, node(k))
		}
		return n
	}
	byStart(roots)
	tree := &TraceTree{}
	for _, r := range roots {
		tree.roots = append(tree.roots, node(r))
	}
	if reached != len(spans) {
		// Every unreached span has a parent inside the set, yet none was
		// reached from a root: they point at each other in a loop.
		return nil, fmt.Errorf("%w: cycle in parent ids", ErrTrace)
	}
	return tree, nil
}
