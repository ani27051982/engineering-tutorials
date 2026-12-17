//go:build integration

// Integration tests: observability stack.
//
// Author: Animesh Kumar Dubey

package integration

// Correlation id + trace context + log aggregation across three in-process
// services. One checkout request goes gateway -> orders -> payments; every
// service is wrapped by the correlation middleware, opens a span from the
// incoming traceparent and logs through its request context into one
// aggregator (the gateway and payments write JSON, orders writes key=value).
// The logs are then queried by correlation id and by trace id, and the rebuilt
// trace tree must match the call graph.

import (
	"fmt"
	"reflect"
	"strconv"
	"strings"
	"testing"

	cid "tutorials/designpatterns/microservices/correlationid"
	dt "tutorials/designpatterns/microservices/distributedtracing"
	la "tutorials/designpatterns/microservices/logaggregation"
)

// tracedShop is three wrapped services sharing one clock, one collector and one
// aggregator.
type tracedShop struct {
	now       int64
	collector *dt.SpanCollector
	logs      *la.Aggregator
	gateway   cid.Handler
}

func newTracedShop(paymentDeclined bool) *tracedShop {
	s := &tracedShop{now: 1000, collector: dt.NewSpanCollector(), logs: la.NewAggregator()}
	clock := func() int64 { return s.now }
	ids := dt.NewSequentialIDGenerator()
	cids := cid.SequentialIDs("cid-")
	sink := func(service, line string) { s.logs.Ingest(service, line) }
	tracer := func(service string) *dt.Tracer { return dt.NewTracer(service, clock, ids, s.collector) }
	mw := func(service string, f cid.LogFormat) *cid.CorrelationMiddleware {
		return cid.NewCorrelationMiddleware(service, cids, clock, sink, f)
	}
	payTracer, orderTracer, gwTracer := tracer("payments"), tracer("orders"), tracer("gateway")

	payments := mw("payments", cid.LogJSON).Wrap(func(req cid.Request, ctx *cid.RequestContext) cid.Response {
		span := payTracer.StartSpanFromHeaders("POST /payments", req.Headers)
		defer span.End() // a deferred End also covers the error path
		s.now += 30
		if paymentDeclined {
			_ = span.SetStatus(dt.StatusError)
			_ = ctx.Log("ERROR", "card declined", map[string]string{"trace_id": span.TraceID()})
			return cid.Response{Status: 402, Body: "declined"}
		}
		_ = span.SetStatus(dt.StatusOK)
		_ = ctx.Log("INFO", "payment captured", map[string]string{"trace_id": span.TraceID(), "amount_cents": "1999"})
		return cid.Response{Status: 200, Body: "paid"}
	})

	orders := mw("orders", cid.LogKV).Wrap(func(req cid.Request, ctx *cid.RequestContext) cid.Response {
		span := orderTracer.StartSpanFromHeaders("POST /orders", req.Headers)
		defer span.End()
		s.now += 5
		_ = ctx.Log("INFO", "creating order", map[string]string{"trace_id": span.TraceID(), "order_id": "42"})
		paid := ctx.Call(payments, cid.Request{Method: "POST", Path: "/payments", Headers: dt.Inject(span.Context(), nil)})
		s.now += 2
		if paid.Status != 200 {
			_ = ctx.Log("WARN", "order cancelled", map[string]string{"trace_id": span.TraceID(), "order_id": "42"})
			return cid.Response{Status: 409}
		}
		return cid.Response{Status: 201}
	})

	s.gateway = mw("gateway", cid.LogJSON).Wrap(func(req cid.Request, ctx *cid.RequestContext) cid.Response {
		span := gwTracer.StartSpanFromHeaders("GET /checkout", req.Headers)
		defer span.End()
		_ = ctx.Log("INFO", "request received", map[string]string{"trace_id": span.TraceID(), "path": req.Path})
		s.now++
		resp := ctx.Call(orders, cid.Request{Method: "POST", Path: "/orders", Headers: dt.Inject(span.Context(), nil)})
		s.now++
		_ = ctx.Log("INFO", "request completed", map[string]string{"trace_id": span.TraceID(), "status": strconv.Itoa(resp.Status)})
		return cid.Response{Status: resp.Status}
	})
	return s
}

func (s *tracedShop) query(t *testing.T, q la.LogQuery) []string {
	t.Helper()
	hits, err := s.logs.Query(q)
	if err != nil {
		t.Fatal(err)
	}
	var out []string
	for _, r := range hits {
		out = append(out, fmt.Sprintf("%d %s %s %s", r.TimestampMs, r.Service, r.Level, r.Message))
	}
	return out
}

func (s *tracedShop) tree(t *testing.T, traceID string) *dt.TraceTree {
	t.Helper()
	tree, err := dt.BuildTrace(s.collector.Trace(traceID))
	if err != nil {
		t.Fatal(err)
	}
	return tree
}

func TestOneIDAndOneTraceFollowTheRequestThroughThreeServices(t *testing.T) {
	s := newTracedShop(false)
	resp := s.gateway(cid.Request{Method: "GET", Path: "/checkout"})
	id, _ := resp.Header(cid.CorrelationHeader)
	if resp.Status != 201 || id != "cid-1" { // generated once at the edge, reused downstream
		t.Fatalf("response = %d %q", resp.Status, id)
	}
	byID := s.query(t, la.LogQuery{Fields: map[string]string{"correlation_id": id}})
	want := []string{
		"1000 gateway INFO request received",
		"1006 orders INFO creating order",
		"1036 payments INFO payment captured",
		"1039 gateway INFO request completed",
	}
	if !reflect.DeepEqual(byID, want) || s.logs.DroppedCount() != 0 {
		t.Fatalf("logs = %q, dropped %d", byID, s.logs.DroppedCount())
	}
	// The logs carry the trace id too, so logs and traces can be joined.
	traceIDs := s.collector.TraceIDs()
	if len(traceIDs) != 1 {
		t.Fatalf("trace ids = %v", traceIDs)
	}
	if got := s.query(t, la.LogQuery{Fields: map[string]string{"trace_id": traceIDs[0]}}); !reflect.DeepEqual(got, byID) {
		t.Fatalf("by trace id = %q", got)
	}
	tree := s.tree(t, traceIDs[0])
	wantTree := []string{"gateway:GET /checkout 39ms", "  orders:POST /orders 37ms", "    payments:POST /payments 30ms"}
	if got := tree.Render(); !reflect.DeepEqual(got, wantTree) {
		t.Fatalf("tree = %q", got)
	}
	var services []string
	for _, n := range tree.CriticalPath() {
		services = append(services, n.Span.Service)
	}
	if !reflect.DeepEqual(services, []string{"gateway", "orders", "payments"}) {
		t.Fatalf("critical path = %v", services)
	}
}

func TestClientSuppliedIDsAreContinuedAndRequestsStaySeparate(t *testing.T) {
	s := newTracedShop(false)
	clientTrace := "4bf92f3577b34da6a3ce929d0e0e4736"
	s.gateway(cid.Request{Method: "GET", Path: "/checkout", Headers: map[string]string{
		"x-correlation-id": "client-7", "traceparent": "00-" + clientTrace + "-00f067aa0ba902b7-01"}})
	s.gateway(cid.Request{Method: "GET", Path: "/checkout"})

	if got := s.collector.TraceIDs(); !reflect.DeepEqual(got, []string{clientTrace, strings.Repeat("0", 31) + "1"}) {
		t.Fatalf("trace ids = %v", got)
	}
	if parent := s.tree(t, clientTrace).Roots()[0].Span.ParentID; parent != "00f067aa0ba902b7" {
		t.Fatalf("root parent = %q (the client's span, not collected here)", parent)
	}
	for _, id := range []string{"client-7", "cid-1"} {
		if n := len(s.query(t, la.LogQuery{Fields: map[string]string{"correlation_id": id}})); n != 4 {
			t.Fatalf("%s has %d lines", id, n)
		}
	}
}

func TestADeclinedPaymentIsFoundByLevelAndMarkedInTheTrace(t *testing.T) {
	s := newTracedShop(true)
	resp := s.gateway(cid.Request{Method: "GET", Path: "/checkout", Headers: map[string]string{cid.CorrelationHeader: "bad id with spaces"}})
	id, _ := resp.Header(cid.CorrelationHeader)
	if resp.Status != 409 {
		t.Fatalf("status = %d", resp.Status)
	}
	problems := s.query(t, la.LogQuery{MinLevel: "WARN", Fields: map[string]string{"correlation_id": id}})
	want := []string{
		"1000 gateway WARN invalid correlation id replaced",
		"1036 payments ERROR card declined",
		"1038 orders WARN order cancelled",
	}
	if !reflect.DeepEqual(problems, want) {
		t.Fatalf("problems = %q", problems)
	}
	counts, err := s.logs.CountByLevel(la.LogQuery{Fields: map[string]string{"correlation_id": id}})
	if err != nil || counts[la.LevelError] != 1 || counts[la.LevelWarn] != 2 {
		t.Fatalf("counts = %v, %v", counts, err)
	}
	lines := s.tree(t, s.collector.TraceIDs()[0]).Render()
	if last := lines[len(lines)-1]; last != "    payments:POST /payments 30ms ERROR" {
		t.Fatalf("last line = %q", last)
	}
}
