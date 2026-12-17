//go:build integration

// Integration tests: saga observability.
//
// Author: Animesh Kumar Dubey

package integration

// An order saga that is traced, correlated and logged. The orders service is
// wrapped by the correlation middleware and runs the saga lesson's
// orchestrator. Every step and every compensation gets a child span of the
// request span and a log line with the correlation id, so a failed saga can be
// investigated from either side: the aggregated logs or the trace tree.

import (
	"errors"
	"reflect"
	"strings"
	"testing"

	cid "tutorials/designpatterns/microservices/correlationid"
	dt "tutorials/designpatterns/microservices/distributedtracing"
	la "tutorials/designpatterns/microservices/logaggregation"
	"tutorials/designpatterns/microservices/saga"
)

func TestFailedSagaShowsCompensationInLogsAndTrace(t *testing.T) {
	var now int64
	clock := func() int64 { return now }
	collector := dt.NewSpanCollector()
	logs := la.NewAggregator()
	tracer := dt.NewTracer("orders", clock, dt.NewSequentialIDGenerator(), collector)
	stock := 5

	placeOrder := func(req cid.Request, ctx *cid.RequestContext) cid.Response {
		root := tracer.StartSpanFromHeaders("place_order", req.Headers)
		rootCtx := root.Context()
		// traced wraps one saga action in a child span plus a log line.
		traced := func(name string, work func() error) func() error {
			return func() error {
				span := tracer.StartSpan(name, &rootCtx)
				defer span.End()
				now += 10
				if err := work(); err != nil {
					_ = span.SetStatus(dt.StatusError)
					_ = ctx.Log("ERROR", name+" failed", map[string]string{"reason": err.Error()})
					return err
				}
				_ = ctx.Log("INFO", name+" done", nil)
				return nil
			}
		}
		result := saga.New().
			Add("reserve_stock",
				traced("reserve_stock", func() error { stock--; return nil }),
				traced("undo reserve_stock", func() error { stock++; return nil })).
			Add("charge_card", traced("charge_card", func() error { return errors.New("card declined") }), nil).
			Run()
		status, level, code := dt.StatusOK, "INFO", 201
		if result.Status != saga.Completed {
			status, level, code = dt.StatusError, "WARN", 409
		}
		_ = root.SetStatus(status)
		_ = ctx.Log(level, "saga "+string(result.Status), map[string]string{"log": strings.Join(result.Log, ",")})
		_, _ = root.End()
		return cid.Response{Status: code}
	}

	service := cid.NewCorrelationMiddleware("orders", func() string { return "cid-1" }, clock,
		func(s, line string) { logs.Ingest(s, line) }, cid.LogKV).Wrap(placeOrder)
	resp := service(cid.Request{Method: "POST", Path: "/orders", Headers: map[string]string{cid.CorrelationHeader: "order-req-9"}})

	if resp.Status != 409 || stock != 5 {
		t.Fatalf("status = %d, stock = %d", resp.Status, stock)
	}
	hits, err := logs.Query(la.LogQuery{Fields: map[string]string{"correlation_id": "order-req-9"}})
	if err != nil {
		t.Fatal(err)
	}
	var messages []string
	for _, r := range hits {
		messages = append(messages, r.Message)
	}
	if want := []string{"reserve_stock done", "charge_card failed", "undo reserve_stock done", "saga COMPENSATED"}; !reflect.DeepEqual(messages, want) {
		t.Fatalf("messages = %q", messages)
	}
	if last := hits[len(hits)-1]; last.Level != la.LevelWarn || last.Fields["log"] != "do:reserve_stock,fail:charge_card,undo:reserve_stock" {
		t.Fatalf("saga line = %+v", last)
	}
	errorsOnly, _ := logs.Query(la.LogQuery{MinLevel: "ERROR"})
	if len(errorsOnly) != 1 || errorsOnly[0].Fields["reason"] != "card declined" {
		t.Fatalf("errors = %+v", errorsOnly)
	}

	tree, err := dt.BuildTrace(collector.Trace(collector.TraceIDs()[0]))
	if err != nil {
		t.Fatal(err)
	}
	want := []string{
		"orders:place_order 30ms ERROR",
		"  orders:reserve_stock 10ms",
		"  orders:charge_card 10ms ERROR",
		"  orders:undo reserve_stock 10ms",
	}
	if got := tree.Render(); !reflect.DeepEqual(got, want) {
		t.Fatalf("tree = %q", got)
	}
}
