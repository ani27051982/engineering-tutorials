// Unit tests for distributedtracing.go in the distributedtracing package.
//
// Author: Animesh Kumar Dubey

package distributedtracing_test

import (
	"errors"
	"reflect"
	"strings"
	"testing"

	dt "tutorials/designpatterns/microservices/distributedtracing"
)

const (
	trace = "4bf92f3577b34da6a3ce929d0e0e4736"
	span  = "00f067aa0ba902b7"
)

type world struct {
	now       int64
	collector *dt.SpanCollector
	tracer    *dt.Tracer
}

func newWorld() *world {
	w := &world{collector: dt.NewSpanCollector()}
	w.tracer = dt.NewTracer("gateway", func() int64 { return w.now }, dt.NewSequentialIDGenerator(), w.collector)
	return w
}

func end(t *testing.T, s *dt.Span) dt.SpanData {
	t.Helper()
	data, err := s.End()
	if err != nil {
		t.Fatal(err)
	}
	return data
}

func TestSequentialIDsHaveW3CLengthsAndStartAtOne(t *testing.T) {
	ids := dt.NewSequentialIDGenerator()
	if got := ids.NextTraceID(); got != strings.Repeat("0", 31)+"1" {
		t.Fatalf("trace id = %q", got)
	}
	if got := ids.NextSpanID(); got != strings.Repeat("0", 15)+"1" {
		t.Fatalf("span id = %q", got)
	}
	if got := ids.NextSpanID(); got != strings.Repeat("0", 15)+"2" {
		t.Fatalf("second span id = %q (the counters are independent)", got)
	}
}

func TestRootSpanStartsANewSampledTrace(t *testing.T) {
	w := newWorld()
	w.now = 7
	root := w.tracer.StartSpan("GET /checkout", nil)
	if root.ParentID() != "" || !root.Context().Sampled || root.TraceID() != strings.Repeat("0", 31)+"1" {
		t.Fatalf("root = %+v parent %q", root.Context(), root.ParentID())
	}
	if data := end(t, root); data.StartMs != 7 || data.Status != dt.StatusUnset || data.Service != "gateway" {
		t.Fatalf("data = %+v", data)
	}
}

func TestChildSpanJoinsTheParentTrace(t *testing.T) {
	w := newWorld()
	root := w.tracer.StartSpan("root", nil)
	ctx := root.Context()
	child := w.tracer.StartSpan("child", &ctx)
	if child.TraceID() != root.TraceID() || child.ParentID() != root.SpanID() || child.SpanID() == root.SpanID() {
		t.Fatalf("child = %+v parent %q", child.Context(), child.ParentID())
	}
}

func TestEndExportsACopyWithDuration(t *testing.T) {
	w := newWorld()
	s := w.tracer.StartSpan("work", nil)
	if err := s.SetAttribute("k", "v1"); err != nil {
		t.Fatal(err)
	}
	_ = s.SetAttribute("k", "v2") // replaces
	_ = s.SetStatus(dt.StatusOK)
	w.now = 25
	data := end(t, s)
	if data.DurationMs() != 25 || data.Status != dt.StatusOK || data.Attributes["k"] != "v2" {
		t.Fatalf("data = %+v", data)
	}
	got := w.collector.Spans()
	if len(got) != 1 || !reflect.DeepEqual(got[0], data) {
		t.Fatalf("collected = %+v", got)
	}
}

func TestEndedSpanRejectsChangesAndSecondEnd(t *testing.T) {
	w := newWorld()
	s := w.tracer.StartSpan("work", nil)
	end(t, s)
	if err := s.SetAttribute("k", "v"); !errors.Is(err, dt.ErrSpanEnded) {
		t.Fatalf("SetAttribute err = %v", err)
	}
	if err := s.SetStatus(dt.StatusError); !errors.Is(err, dt.ErrSpanEnded) {
		t.Fatalf("SetStatus err = %v", err)
	}
	if _, err := s.End(); !errors.Is(err, dt.ErrSpanEnded) {
		t.Fatalf("End err = %v", err)
	}
	if n := len(w.collector.Spans()); n != 1 {
		t.Fatalf("exported %d times", n)
	}
}

func TestUnknownStatusIsRejected(t *testing.T) {
	s := newWorld().tracer.StartSpan("work", nil)
	if err := s.SetStatus("BROKEN"); !errors.Is(err, dt.ErrUnknownStatus) {
		t.Fatalf("err = %v", err)
	}
}

func TestUnsampledSpanPropagatesButIsNotExported(t *testing.T) {
	w := newWorld()
	in := w.tracer.StartSpanFromHeaders("in", map[string]string{"traceparent": "00-" + trace + "-" + span + "-00"})
	ctx := in.Context()
	out := w.tracer.StartSpan("out", &ctx)
	if out.Context().Sampled || out.TraceID() != trace {
		t.Fatalf("out = %+v", out.Context())
	}
	end(t, out)
	end(t, in)
	if n := len(w.collector.Spans()); n != 0 {
		t.Fatalf("collected %d unsampled spans", n)
	}
}

func TestParseTraceparent(t *testing.T) {
	cases := map[string]bool{
		"00-" + trace + "-" + span + "-01":                    true,
		"00-" + trace + "-" + span + "-00":                    true,
		"00-" + strings.ToUpper(trace) + "-" + span + "-01":   false,
		"00-" + strings.Repeat("0", 32) + "-" + span + "-01":  false,
		"00-" + trace + "-" + strings.Repeat("0", 16) + "-01": false,
		"01-" + trace + "-" + span + "-01":                    false,
		"00-" + trace + "-" + span + "-01-extra":              false,
		" 00-" + trace + "-" + span + "-01":                   false,
		"00-" + trace[:31] + "-" + span + "-01":               false,
		"":                                                    false,
		"00_" + trace + "_" + span + "_01":                    false,
		"00-" + trace + "-" + span + "-0g":                    false,
	}
	for header, valid := range cases {
		if _, ok := dt.ParseTraceparent(header); ok != valid {
			t.Errorf("ParseTraceparent(%q) ok = %v, want %v", header, ok, valid)
		}
	}
}

func TestFormatAndParseRoundTrip(t *testing.T) {
	ctx, ok := dt.ParseTraceparent("00-" + trace + "-" + span + "-03")
	if !ok || !ctx.Sampled {
		t.Fatalf("ctx = %+v ok = %v", ctx, ok)
	}
	if got := dt.FormatTraceparent(ctx); got != "00-"+trace+"-"+span+"-01" {
		t.Fatalf("formatted = %q (other flag bits are dropped)", got)
	}
}

func TestInjectReplacesOtherCasedHeaderAndExtractIgnoresCase(t *testing.T) {
	ctx := dt.SpanContext{TraceID: trace, SpanID: span, Sampled: true}
	headers := dt.Inject(ctx, map[string]string{"TraceParent": "stale", "accept": "*/*"})
	if len(headers) != 2 || headers["traceparent"] != "00-"+trace+"-"+span+"-01" {
		t.Fatalf("headers = %v", headers)
	}
	if got, ok := dt.Extract(map[string]string{"TRACEPARENT": headers["traceparent"]}); !ok || got != ctx {
		t.Fatalf("extract = %+v %v", got, ok)
	}
	if _, ok := dt.Extract(nil); ok {
		t.Fatal("extract from nil headers found a context")
	}
	if got := dt.Inject(ctx, nil); len(got) != 1 {
		t.Fatalf("inject into nil = %v", got)
	}
}

func TestStartSpanFromHeadersContinuesOrRestarts(t *testing.T) {
	w := newWorld()
	cont := w.tracer.StartSpanFromHeaders("a", map[string]string{"traceparent": "00-" + trace + "-" + span + "-01"})
	if cont.TraceID() != trace || cont.ParentID() != span {
		t.Fatalf("continued = %+v parent %q", cont.Context(), cont.ParentID())
	}
	for _, headers := range []map[string]string{nil, {"traceparent": "garbage"}} {
		fresh := w.tracer.StartSpanFromHeaders("b", headers)
		if fresh.ParentID() != "" || fresh.TraceID() == trace {
			t.Fatalf("headers %v did not start a new trace", headers)
		}
	}
}

func sd(id, parent, name string, start, endMs int64, status dt.SpanStatus) dt.SpanData {
	return dt.SpanData{TraceID: trace, SpanID: id, ParentID: parent, Name: name, Service: "svc",
		StartMs: start, EndMs: endMs, Status: status}
}

func TestBuildTraceNestsChildrenInStartOrderAndMarksErrors(t *testing.T) {
	tree, err := dt.BuildTrace([]dt.SpanData{
		sd("c", "a", "late", 10, 20, dt.StatusOK), sd("a", "", "root", 0, 30, dt.StatusOK),
		sd("b", "a", "early", 5, 25, dt.StatusError), sd("d", "b", "leaf", 6, 7, dt.StatusUnset),
	})
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"svc:root 30ms", "  svc:early 20ms ERROR", "    svc:leaf 1ms", "  svc:late 10ms"}
	if got := tree.Render(); !reflect.DeepEqual(got, want) {
		t.Fatalf("render = %q", got)
	}
	var names []string
	for _, n := range tree.CriticalPath() {
		names = append(names, n.Span.Name)
	}
	if !reflect.DeepEqual(names, []string{"root", "early", "leaf"}) {
		t.Fatalf("critical path = %v", names)
	}
}

func TestOrphanBecomesAnExtraRoot(t *testing.T) {
	tree, err := dt.BuildTrace([]dt.SpanData{sd("b", "missing", "orphan", 3, 4, dt.StatusOK), sd("a", "", "root", 0, 9, dt.StatusOK)})
	if err != nil {
		t.Fatal(err)
	}
	roots := tree.Roots()
	if len(roots) != 2 || roots[0].Span.Name != "root" || roots[1].Span.Name != "orphan" {
		t.Fatalf("roots = %v", tree.Render())
	}
}

func TestBuildTraceRejectsBadInput(t *testing.T) {
	other := sd("b", "", "x", 0, 1, dt.StatusOK)
	other.TraceID = strings.Repeat("f", 32)
	bad := map[string][]dt.SpanData{
		"empty":     nil,
		"mixed":     {sd("a", "", "x", 0, 1, dt.StatusOK), other},
		"duplicate": {sd("a", "", "x", 0, 1, dt.StatusOK), sd("a", "", "y", 0, 1, dt.StatusOK)},
		"cycle":     {sd("a", "", "root", 0, 9, dt.StatusOK), sd("b", "c", "x", 1, 2, dt.StatusOK), sd("c", "b", "y", 1, 2, dt.StatusOK)},
	}
	for name, spans := range bad {
		if _, err := dt.BuildTrace(spans); !errors.Is(err, dt.ErrTrace) {
			t.Errorf("%s: err = %v", name, err)
		}
	}
}

func TestCollectorGroupsByTraceInFirstSeenOrder(t *testing.T) {
	c := dt.NewSpanCollector()
	a := sd("1", "", "a", 0, 1, dt.StatusOK)
	b := sd("2", "", "b", 0, 1, dt.StatusOK)
	b.TraceID = strings.Repeat("f", 32)
	c.Export(b)
	c.Export(a)
	c.Export(sd("3", "1", "c", 0, 1, dt.StatusOK))
	if got := c.TraceIDs(); !reflect.DeepEqual(got, []string{b.TraceID, trace}) {
		t.Fatalf("trace ids = %v", got)
	}
	if got := c.Trace(trace); len(got) != 2 || got[0].Name != "a" || got[1].Name != "c" {
		t.Fatalf("trace = %+v", got)
	}
}
