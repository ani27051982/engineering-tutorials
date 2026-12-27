//go:build regression

// Regression tests: observability bugs.
//
// Author: Animesh Kumar Dubey

package regression

// Named regression tests for the observability lessons (distributed tracing,
// log aggregation, correlation id). Each test name says which bug it guards
// against.

import (
	"reflect"
	"strings"
	"testing"

	"tutorials/designpatterns/microservices/correlationid"
	dt "tutorials/designpatterns/microservices/distributedtracing"
	la "tutorials/designpatterns/microservices/logaggregation"
)

func newTestTracer() *dt.Tracer {
	return dt.NewTracer("s", func() int64 { return 0 }, dt.NewSequentialIDGenerator(), dt.NewSpanCollector())
}

// Bug: accepting an all-zero trace id glued unrelated requests into one
// giant trace.
func TestRegressionAllZeroTraceIDStartsANewTrace(t *testing.T) {
	header := "00-" + strings.Repeat("0", 32) + "-00f067aa0ba902b7-01"
	if _, ok := dt.ParseTraceparent(header); ok {
		t.Fatal("all-zero trace id accepted")
	}
	s := newTestTracer().StartSpanFromHeaders("x", map[string]string{"traceparent": header})
	if s.ParentID() != "" || s.TraceID() == strings.Repeat("0", 32) {
		t.Fatalf("span = %+v parent %q", s.Context(), s.ParentID())
	}
}

// Bug: drawing a fresh trace id for every span split one request into many
// traces.
func TestRegressionChildSpanKeepsTheParentTraceID(t *testing.T) {
	tr := newTestTracer()
	root := tr.StartSpan("root", nil)
	rc := root.Context()
	child := tr.StartSpan("a", &rc)
	cc := child.Context()
	if grandchild := tr.StartSpan("b", &cc); grandchild.TraceID() != root.TraceID() {
		t.Fatalf("grandchild trace %q, root trace %q", grandchild.TraceID(), root.TraceID())
	}
}

// Bug: json.Decoder.Decode stops after the first value, so a line with
// garbage (or a second object) after the JSON object was accepted.
func TestRegressionJSONLineWithTrailingGarbageIsDropped(t *testing.T) {
	agg := la.NewAggregator()
	agg.Ingest("orders", `{"ts":1,"level":"INFO","msg":"x"} garbage`)
	agg.Ingest("orders", `{"ts":1,"level":"INFO","msg":"x"}{"ts":2}`)
	if agg.DroppedCount() != 2 || len(agg.Records()) != 0 {
		t.Fatalf("dropped = %d, records = %+v", agg.DroppedCount(), agg.Records())
	}
}

// Bug: sort.Slice (not stable) reordered lines that share a millisecond.
func TestRegressionEqualTimestampsKeepArrivalOrder(t *testing.T) {
	agg := la.NewAggregator()
	var want []string
	for _, msg := range []string{"m1", "m2", "m3", "m4", "m5", "m6", "m7", "m8", "m9", "m10", "m11", "m12", "m13"} {
		agg.Ingest("svc-"+msg, "ts=5 level=INFO msg="+msg)
		want = append(want, msg)
	}
	hits, err := agg.Query(la.LogQuery{})
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, r := range hits {
		got = append(got, r.Message)
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("order = %v", got)
	}
}

// Bug: one malformed line stopped the pipeline instead of being counted.
func TestRegressionUnparseableLineIsCountedNotFatal(t *testing.T) {
	agg := la.NewAggregator()
	if agg.Ingest("orders", `{"ts":1,"level":"INFO","msg":"x"`) || !agg.Ingest("orders", "ts=2 level=INFO msg=y") {
		t.Fatal("ingest results are wrong")
	}
	if agg.DroppedCount() != 1 {
		t.Fatalf("dropped = %d", agg.DroppedCount())
	}
}

// Bug: echoing the raw header let a client inject CR/LF and forge response
// headers and log lines.
func TestRegressionInvalidCorrelationIDIsReplacedNotEchoed(t *testing.T) {
	var lines []string
	h := correlationid.NewCorrelationMiddleware("gw", correlationid.SequentialIDs("gw-"), func() int64 { return 0 },
		func(_, line string) { lines = append(lines, line) }, correlationid.LogKV).
		Wrap(func(correlationid.Request, *correlationid.RequestContext) correlationid.Response {
			return correlationid.Response{Status: 200}
		})
	resp := h(correlationid.Request{Headers: map[string]string{correlationid.CorrelationHeader: "x\r\nSet-Cookie: admin=1"}})
	if id, _ := resp.Header(correlationid.CorrelationHeader); id != "gw-1" {
		t.Fatalf("response id = %q", id)
	}
	for _, line := range lines {
		if strings.Contains(line, "Set-Cookie") {
			t.Fatalf("bad value logged: %q", line)
		}
	}
}

// Bug: the downstream service generated its own id because the caller forgot
// the header.
func TestRegressionDownstreamRequestCarriesTheSameID(t *testing.T) {
	var seen []string
	none := func(_, _ string) {}
	clock := func() int64 { return 0 }
	pay := correlationid.NewCorrelationMiddleware("pay", correlationid.SequentialIDs("pay-"), clock, none, correlationid.LogKV).
		Wrap(func(_ correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
			seen = append(seen, ctx.CorrelationID())
			return correlationid.Response{Status: 200}
		})
	orders := correlationid.NewCorrelationMiddleware("orders", correlationid.SequentialIDs("ord-"), clock, none, correlationid.LogKV).
		Wrap(func(_ correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
			return ctx.Call(pay, correlationid.Request{Method: "POST", Path: "/pay"})
		})
	orders(correlationid.Request{Headers: map[string]string{correlationid.CorrelationHeader: "abc"}})
	if !reflect.DeepEqual(seen, []string{"abc"}) {
		t.Fatalf("seen = %v", seen)
	}
}

// Bug: only \n was escaped, so a bare CR, a terminal escape or U+2028 reached the
// log as it was and forged or garbled a key=value line.
func TestRegressionControlCharactersCannotForgeAKeyValueLine(t *testing.T) {
	var lines []string
	h := correlationid.NewCorrelationMiddleware("gw", correlationid.SequentialIDs("gw-"), func() int64 { return 0 },
		func(_, line string) { lines = append(lines, line) }, correlationid.LogKV).
		Wrap(func(_ correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
			_ = ctx.Log("INFO", "ok\rts=1", map[string]string{"agent": "\x1b[2K\u2028\t", "path": "/a\r\n\"\\"})
			return correlationid.Response{Status: 200}
		})
	h(correlationid.Request{Method: "GET", Path: "/"})
	want := []string{`ts=0 level=INFO msg="ok\rts=1" agent="\u001b[2K\u2028` + "\t" + `" correlation_id=gw-1 path="/a\r\n\"\\"`}
	if !reflect.DeepEqual(lines, want) {
		t.Fatalf("lines = %q, want %q", lines, want)
	}
}
