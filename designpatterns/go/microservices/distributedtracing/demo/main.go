// Command demo runs the Distributed Tracing lesson and prints each step.
//
// A checkout request crosses three services. Each service starts a span;
// the span context travels between them in the W3C traceparent header, so
// all spans share one trace id and each knows its parent. The collector then
// rebuilds the tree, renders it with durations and finds the critical path
// (the chain that decided the total latency). Time is a manual millisecond
// clock and ids are sequential, so the output is identical on every run.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/distributedtracing/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	dt "tutorials/designpatterns/microservices/distributedtracing"
)

func main() {
	fmt.Println("== Distributed tracing ==")
	var now int64
	clock := func() int64 { return now }
	collector := dt.NewSpanCollector()
	ids := dt.NewSequentialIDGenerator()
	gateway := dt.NewTracer("gateway", clock, ids, collector)
	orders := dt.NewTracer("orders", clock, ids, collector)
	payments := dt.NewTracer("payments", clock, ids, collector)

	root := gateway.StartSpan("GET /checkout", nil)
	// Inject writes the context into outgoing headers; the next service
	// Extracts it. Only this header crosses the process boundary.
	headers := dt.Inject(root.Context(), nil)
	fmt.Printf("outgoing %s: %s\n", dt.TraceparentHeader, headers[dt.TraceparentHeader])

	now = 2
	ord := orders.StartSpanFromHeaders("POST /orders", headers)
	now = 5
	stock := orders.StartSpan("SELECT stock", ptr(ord.Context()))
	now = 9
	_, _ = stock.End()
	pay := payments.StartSpanFromHeaders("POST /charge", dt.Inject(ord.Context(), nil))
	_ = pay.SetAttribute("amount_cents", "2500")
	_ = pay.SetStatus(dt.StatusError) // the card was declined
	now = 31
	_, _ = pay.End()
	now = 33
	_, _ = ord.End()
	now = 35
	_, _ = root.End()
	fmt.Printf("all spans share trace %s: %v\n", root.TraceID(), len(collector.TraceIDs()) == 1)

	tree, _ := dt.BuildTrace(collector.Trace(root.TraceID()))
	fmt.Println("Render() ->")
	for _, line := range tree.Render() {
		fmt.Printf("  %s\n", line)
	}
	var path []string
	for _, n := range tree.CriticalPath() {
		path = append(path, fmt.Sprintf("%s:%s", n.Span.Service, n.Span.Name))
	}
	fmt.Printf("CriticalPath() -> %v\n", path)

	// Edge case: a missing or malformed header starts a fresh trace instead of failing.
	lone := orders.StartSpanFromHeaders("GET /orders", map[string]string{"traceparent": "garbage"})
	fmt.Printf("bad traceparent -> new trace %v, parent %q\n", lone.TraceID() != root.TraceID(), lone.ParentID())
	_, ok := dt.ParseTraceparent("00-" + "00000000000000000000000000000000" + "-0000000000000001-01")
	fmt.Printf("ParseTraceparent(all-zero trace id) -> ok %v\n", ok)

	if _, err := root.End(); err != nil {
		fmt.Printf("root.End() again -> error: %v\n", err)
	}
	if err := root.SetAttribute("late", "x"); err != nil {
		fmt.Printf("SetAttribute after End -> error: %v\n", err)
	}
	if _, err := dt.BuildTrace(nil); err != nil {
		fmt.Printf("BuildTrace(no spans) -> error: %v\n", err)
	}
}

func ptr(c dt.SpanContext) *dt.SpanContext { return &c }
