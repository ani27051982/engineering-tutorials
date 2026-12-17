//go:build regression

// Regression tests: observability.
//
// Author: Animesh Kumar Dubey

package regression

// Every case of the observability fixtures: distributedtracing.json,
// logaggregation.json and correlationid.json.

import (
	"encoding/json"
	"fmt"
	"reflect"
	"sort"
	"strings"
	"testing"

	"tutorials/designpatterns/microservices/correlationid"
	dt "tutorials/designpatterns/microservices/distributedtracing"
	la "tutorials/designpatterns/microservices/logaggregation"
)

// obsSameJSON compares an actual value with a decoded fixture value through
// their JSON encodings, so []string and []any (or nil and null) compare equal.
func obsSameJSON(t *testing.T, got, want any) bool {
	t.Helper()
	g, err := json.Marshal(got)
	if err != nil {
		t.Fatal(err)
	}
	w, err := json.Marshal(want)
	if err != nil {
		t.Fatal(err)
	}
	return string(g) == string(w)
}

type tracingFixture struct {
	Traceparent []struct {
		Name     string  `json:"name"`
		Header   string  `json:"header"`
		Expected *string `json:"expected"`
	} `json:"traceparent"`
	Scripts []struct {
		Name     string  `json:"name"`
		Ops      [][]any `json:"ops"`
		Expected []any   `json:"expected"`
	} `json:"scripts"`
	Trees []struct {
		Name  string `json:"name"`
		Spans []struct {
			TraceID  string  `json:"trace_id"`
			SpanID   string  `json:"span_id"`
			ParentID *string `json:"parent_id"`
			Name     string  `json:"name"`
			Service  string  `json:"service"`
			StartMs  int64   `json:"start_ms"`
			EndMs    int64   `json:"end_ms"`
			Status   string  `json:"status"`
		} `json:"spans"`
		Expected json.RawMessage `json:"expected"`
	} `json:"trees"`
}

func TestFixtureDistributedTracingTraceparent(t *testing.T) {
	var fx tracingFixture
	loadFixture(t, "distributedtracing", &fx)
	for _, c := range fx.Traceparent {
		t.Run(c.Name, func(t *testing.T) {
			ctx, ok := dt.ParseTraceparent(c.Header)
			switch {
			case c.Expected == nil && ok:
				t.Fatalf("parsed %q, want invalid", c.Header)
			case c.Expected != nil && (!ok || dt.FormatTraceparent(ctx) != *c.Expected):
				t.Fatalf("got %+v ok=%v, want %q", ctx, ok, *c.Expected)
			}
		})
	}
}

// collectedLine is "<span id> <parent id or -> <service>:<name> <start>..<end> <STATUS>"
// plus " k=v" per attribute, sorted by key.
func collectedLine(s dt.SpanData) string {
	parent := s.ParentID
	if parent == "" {
		parent = "-"
	}
	line := fmt.Sprintf("%s %s %s:%s %d..%d %s", s.SpanID, parent, s.Service, s.Name, s.StartMs, s.EndMs, s.Status)
	keys := make([]string, 0, len(s.Attributes))
	for k := range s.Attributes {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		line += " " + k + "=" + s.Attributes[k]
	}
	return line
}

// tracingWorld runs one script: a shared clock, id generator and collector,
// and one tracer per service.
type tracingWorld struct {
	now       int64
	ids       *dt.SequentialIDGenerator
	collector *dt.SpanCollector
	tracers   map[string]*dt.Tracer
	spans     map[string]*dt.Span
}

func (w *tracingWorld) tracer(service string) *dt.Tracer {
	if w.tracers[service] == nil {
		w.tracers[service] = dt.NewTracer(service, func() int64 { return w.now }, w.ids, w.collector)
	}
	return w.tracers[service]
}

func (w *tracingWorld) started(handle string, s *dt.Span) any {
	w.spans[handle] = s
	return dt.FormatTraceparent(s.Context())
}

func errorOrNil(err error) any {
	if err != nil {
		return errorMarker
	}
	return nil
}

func (w *tracingWorld) run(t *testing.T, op []any) any {
	t.Helper()
	str := func(i int) string { return op[i].(string) }
	switch op[0] {
	case "advance":
		w.now += int64(op[1].(float64))
		return nil
	case "start":
		if op[4] == nil {
			return w.started(str(1), w.tracer(str(2)).StartSpan(str(3), nil))
		}
		ctx := w.spans[str(4)].Context()
		return w.started(str(1), w.tracer(str(2)).StartSpan(str(3), &ctx))
	case "start_via_header":
		headers := dt.Inject(w.spans[str(4)].Context(), map[string]string{})
		return w.started(str(1), w.tracer(str(2)).StartSpanFromHeaders(str(3), headers))
	case "start_from_header":
		headers := map[string]string{}
		if op[4] != nil {
			headers["traceparent"] = str(4)
		}
		return w.started(str(1), w.tracer(str(2)).StartSpanFromHeaders(str(3), headers))
	case "attr":
		return errorOrNil(w.spans[str(1)].SetAttribute(str(2), str(3)))
	case "status":
		return errorOrNil(w.spans[str(1)].SetStatus(dt.SpanStatus(str(2))))
	case "end":
		_, err := w.spans[str(1)].End()
		return errorOrNil(err)
	case "collected":
		lines := []string{}
		for _, s := range w.collector.Spans() {
			lines = append(lines, collectedLine(s))
		}
		return lines
	case "tree", "critical_path":
		tree, err := dt.BuildTrace(w.collector.Trace(w.spans[str(1)].TraceID()))
		if err != nil {
			t.Fatal(err)
		}
		if op[0] == "tree" {
			return tree.Render()
		}
		return pathNames(tree)
	}
	t.Fatalf("unknown op %v", op)
	return nil
}

func pathNames(tree *dt.TraceTree) []string {
	var out []string
	for _, n := range tree.CriticalPath() {
		out = append(out, n.Span.Service+":"+n.Span.Name)
	}
	return out
}

func TestFixtureDistributedTracingScripts(t *testing.T) {
	var fx tracingFixture
	loadFixture(t, "distributedtracing", &fx)
	for _, c := range fx.Scripts {
		t.Run(c.Name, func(t *testing.T) {
			w := &tracingWorld{ids: dt.NewSequentialIDGenerator(), collector: dt.NewSpanCollector(),
				tracers: map[string]*dt.Tracer{}, spans: map[string]*dt.Span{}}
			for i, op := range c.Ops {
				if got := w.run(t, op); !obsSameJSON(t, got, c.Expected[i]) {
					t.Fatalf("op %d %v = %v, want %v", i, op, got, c.Expected[i])
				}
			}
		})
	}
}

func TestFixtureDistributedTracingTrees(t *testing.T) {
	var fx tracingFixture
	loadFixture(t, "distributedtracing", &fx)
	for _, c := range fx.Trees {
		t.Run(c.Name, func(t *testing.T) {
			var spans []dt.SpanData
			for _, s := range c.Spans {
				parent := ""
				if s.ParentID != nil {
					parent = *s.ParentID
				}
				spans = append(spans, dt.SpanData{TraceID: s.TraceID, SpanID: s.SpanID, ParentID: parent, Name: s.Name,
					Service: s.Service, StartMs: s.StartMs, EndMs: s.EndMs, Status: dt.SpanStatus(s.Status)})
			}
			tree, err := dt.BuildTrace(spans)
			if string(c.Expected) == `"error"` {
				if err == nil {
					t.Fatal("expected an error")
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			var want struct {
				Tree         []string `json:"tree"`
				CriticalPath []string `json:"critical_path"`
			}
			if err := json.Unmarshal(c.Expected, &want); err != nil {
				t.Fatal(err)
			}
			if got := tree.Render(); !reflect.DeepEqual(got, want.Tree) {
				t.Fatalf("render = %q, want %q", got, want.Tree)
			}
			if got := pathNames(tree); !reflect.DeepEqual(got, want.CriticalPath) {
				t.Fatalf("critical path = %q, want %q", got, want.CriticalPath)
			}
		})
	}
}

type parsedLine struct {
	Ts      int64             `json:"ts"`
	Service string            `json:"service"`
	Level   string            `json:"level"`
	Message string            `json:"message"`
	Fields  map[string]string `json:"fields"`
}

func TestFixtureLogAggregation(t *testing.T) {
	var fx struct {
		Parse []struct {
			Name     string      `json:"name"`
			Service  string      `json:"service"`
			Line     string      `json:"line"`
			Expected *parsedLine `json:"expected"`
		} `json:"parse"`
		Format []struct {
			Name    string            `json:"name"`
			Ts      int64             `json:"ts"`
			Level   string            `json:"level"`
			Message string            `json:"message"`
			Fields  map[string]string `json:"fields"`
			JSON    string            `json:"json"`
			KV      string            `json:"kv"`
		} `json:"format"`
		Cases []struct {
			Name            string         `json:"name"`
			Lines           [][2]string    `json:"lines"`
			ExpectedDropped int            `json:"expected_dropped"`
			ExpectedCounts  map[string]int `json:"expected_counts"`
			Queries         []struct {
				Query struct {
					Service  string            `json:"service"`
					MinLevel string            `json:"min_level"`
					FromTs   *int64            `json:"from_ts"`
					ToTs     *int64            `json:"to_ts"`
					Fields   map[string]string `json:"fields"`
				} `json:"query"`
				Expected json.RawMessage `json:"expected"`
			} `json:"queries"`
		} `json:"cases"`
	}
	loadFixture(t, "logaggregation", &fx)
	for _, c := range fx.Parse {
		t.Run("parse/"+c.Name, func(t *testing.T) {
			r, ok := la.ParseLine(c.Service, c.Line)
			var got *parsedLine
			if ok {
				got = &parsedLine{r.TimestampMs, r.Service, r.Level.String(), r.Message, r.Fields}
			}
			if !reflect.DeepEqual(got, c.Expected) {
				t.Fatalf("got %+v, want %+v", got, c.Expected)
			}
		})
	}
	for _, c := range fx.Format {
		t.Run("format/"+c.Name, func(t *testing.T) {
			level, err := la.ParseLevel(c.Level)
			if err != nil {
				t.Fatal(err)
			}
			if got := la.FormatJSONLine(c.Ts, level, c.Message, c.Fields); got != c.JSON {
				t.Errorf("json = %q, want %q", got, c.JSON)
			}
			if got := la.FormatKeyValueLine(c.Ts, level, c.Message, c.Fields); got != c.KV {
				t.Errorf("kv = %q, want %q", got, c.KV)
			}
		})
	}
	for _, c := range fx.Cases {
		t.Run("cases/"+c.Name, func(t *testing.T) {
			agg := la.NewAggregator()
			for _, l := range c.Lines {
				agg.Ingest(l[0], l[1])
			}
			if agg.DroppedCount() != c.ExpectedDropped {
				t.Errorf("dropped = %d, want %d", agg.DroppedCount(), c.ExpectedDropped)
			}
			counts, err := agg.CountByLevel(la.LogQuery{})
			if err != nil {
				t.Fatal(err)
			}
			gotCounts := map[string]int{}
			for level, n := range counts {
				gotCounts[level.String()] = n
			}
			if !reflect.DeepEqual(gotCounts, c.ExpectedCounts) {
				t.Errorf("counts = %v, want %v", gotCounts, c.ExpectedCounts)
			}
			for _, q := range c.Queries {
				hits, err := agg.Query(la.LogQuery{Service: q.Query.Service, MinLevel: q.Query.MinLevel,
					FromTs: q.Query.FromTs, ToTs: q.Query.ToTs, Fields: q.Query.Fields})
				if string(q.Expected) == `"error"` {
					if err == nil {
						t.Errorf("query %+v: expected an error", q.Query)
					}
					continue
				}
				if err != nil {
					t.Fatalf("query %+v: %v", q.Query, err)
				}
				var want, got []string
				if err := json.Unmarshal(q.Expected, &want); err != nil {
					t.Fatal(err)
				}
				for _, r := range hits {
					got = append(got, fmt.Sprintf("%d %s %s %s", r.TimestampMs, r.Service, r.Level, r.Message))
				}
				if strings.Join(got, "\n") != strings.Join(want, "\n") {
					t.Errorf("query %+v = %q, want %q", q.Query, got, want)
				}
			}
		})
	}
}

// checkoutChain builds gateway (JSON logs) -> orders (key=value) -> payments
// (key=value) at a constant clock of 1000, as the contract describes.
func checkoutChain(logs *[]string) correlationid.Handler {
	sink := func(service, line string) { *logs = append(*logs, service+"|"+line) }
	clock := func() int64 { return 1000 }
	payments := correlationid.NewCorrelationMiddleware("payments", correlationid.SequentialIDs("pay-"), clock, sink, correlationid.LogKV).
		Wrap(func(req correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
			_ = ctx.Log("INFO", "payment captured", map[string]string{"amount_cents": "1999"})
			return correlationid.Response{Status: 200, Body: "paid"}
		})
	orders := correlationid.NewCorrelationMiddleware("orders", correlationid.SequentialIDs("ord-"), clock, sink, correlationid.LogKV).
		Wrap(func(req correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
			_ = ctx.Log("INFO", "creating order", map[string]string{"order_id": "42"})
			ctx.Call(payments, correlationid.Request{Method: "POST", Path: "/payments"})
			return correlationid.Response{Status: 201, Body: "order 42"}
		})
	return correlationid.NewCorrelationMiddleware("gateway", correlationid.SequentialIDs("gw-"), clock, sink, correlationid.LogJSON).
		Wrap(func(req correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
			_ = ctx.Log("INFO", "request received", map[string]string{"path": req.Path})
			resp := ctx.Call(orders, correlationid.Request{Method: "POST", Path: "/orders"})
			_ = ctx.Log("INFO", "request completed", map[string]string{"status": fmt.Sprint(resp.Status)})
			return correlationid.Response{Status: resp.Status, Body: resp.Body}
		})
}

func TestFixtureCorrelationID(t *testing.T) {
	var fx struct {
		Validation []struct {
			Name     string `json:"name"`
			Value    string `json:"value"`
			Expected bool   `json:"expected"`
		} `json:"validation"`
		Requests []struct {
			Name     string            `json:"name"`
			Headers  map[string]string `json:"headers"`
			Expected struct {
				ResponseHeader string   `json:"response_header"`
				Status         int      `json:"status"`
				Logs           []string `json:"logs"`
			} `json:"expected"`
		} `json:"requests"`
	}
	loadFixture(t, "correlationid", &fx)
	for _, c := range fx.Validation {
		t.Run("validation/"+c.Name, func(t *testing.T) {
			if got := correlationid.IsValidCorrelationID(c.Value); got != c.Expected {
				t.Fatalf("IsValidCorrelationID(%q) = %v", c.Value, got)
			}
		})
	}
	for _, c := range fx.Requests {
		t.Run("requests/"+c.Name, func(t *testing.T) {
			var logs []string
			resp := checkoutChain(&logs)(correlationid.Request{Method: "GET", Path: "/checkout", Headers: c.Headers})
			id, _ := resp.Header(correlationid.CorrelationHeader)
			if id != c.Expected.ResponseHeader || resp.Status != c.Expected.Status {
				t.Errorf("response = %q %d, want %q %d", id, resp.Status, c.Expected.ResponseHeader, c.Expected.Status)
			}
			if !reflect.DeepEqual(logs, c.Expected.Logs) {
				t.Errorf("logs =\n%s\nwant\n%s", strings.Join(logs, "\n"), strings.Join(c.Expected.Logs, "\n"))
			}
		})
	}
}
