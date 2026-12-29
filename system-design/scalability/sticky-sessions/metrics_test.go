// Unit tests for the Prometheus text exposition helpers.
//
// Author: Animesh Kumar Dubey
package sticky

import (
	"strings"
	"testing"
	"time"
)

func TestCounterVecSumWhereAndExposition(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("sticky_requests_total", "Requests.", "backend", "code")
	c.Inc("b1", "200")
	c.Inc("b1", "200")
	c.Inc("b1", "502")
	c.Inc("b2", "200")
	if c.SumWhere(0, "b1") != 3 || c.SumWhere(1, "200") != 3 || c.SumWhere(0, "b9") != 0 || c.Total() != 4 {
		t.Fatalf("sums %v %v %v", c.SumWhere(0, "b1"), c.SumWhere(1, "200"), c.Total())
	}
	out := r.String()
	for _, want := range []string{
		"# TYPE sticky_requests_total counter",
		`sticky_requests_total{backend="b1",code="200"} 2`,
		`sticky_requests_total{backend="b1",code="502"} 1`,
		`sticky_requests_total{backend="b2",code="200"} 1`,
	} {
		if !strings.Contains(out, want+"\n") && !strings.HasSuffix(out, want) {
			t.Errorf("missing %q in\n%s", want, out)
		}
	}
}

func TestHistogramVecExposition(t *testing.T) {
	r := NewRegistry()
	h := r.NewHistogramVec("sticky_request_duration_seconds", "Latency.", "backend", []float64{0.001, 0.01})
	h.With("b2").Observe(0.0005)
	h.With("b2").Observe(0.005)
	h.With("b1").Observe(0.5)
	if v := h.Values(); len(v) != 2 || v[0] != "b1" {
		t.Fatalf("values %v", v)
	}
	out := r.String()
	for _, want := range []string{
		"# TYPE sticky_request_duration_seconds histogram",
		`sticky_request_duration_seconds_bucket{backend="b1",le="0.01"} 0`,
		`sticky_request_duration_seconds_bucket{backend="b1",le="+Inf"} 1`,
		`sticky_request_duration_seconds_bucket{backend="b2",le="0.001"} 1`,
		`sticky_request_duration_seconds_bucket{backend="b2",le="0.01"} 2`,
		`sticky_request_duration_seconds_count{backend="b2"} 2`,
	} {
		if !strings.Contains(out, want+"\n") {
			t.Errorf("missing %q in\n%s", want, out)
		}
	}
	if strings.Index(out, `backend="b1"`) > strings.Index(out, `backend="b2"`) {
		t.Error("series must come out in label order")
	}
}

func TestGaugeFuncAndEscaping(t *testing.T) {
	r := NewRegistry()
	r.NewGaugeFunc("sticky_backend_state", "State.", []string{"backend", "state"}, func() map[string]float64 {
		return map[string]float64{JoinLabelValues("b\"1", "up"): 1}
	})
	if out := r.String(); !strings.Contains(out, `sticky_backend_state{backend="b\"1",state="up"} 1`) {
		t.Fatalf("got\n%s", out)
	}
}

func TestPercentileNearestRank(t *testing.T) {
	s := []float64{5, 1, 4, 2, 3, 6, 7, 8, 9, 10}
	if Percentile(s, 50) != 5 || Percentile(s, 99) != 10 || Percentile(s, 10) != 1 {
		t.Fatalf("got %v %v %v", Percentile(s, 50), Percentile(s, 99), Percentile(s, 10))
	}
	if Percentile(nil, 50) != 0 {
		t.Fatal("empty")
	}
}

// blockedWriter is a scraper that does not read.
type blockedWriter struct{ entered, release chan struct{} }

func (b blockedWriter) Write(p []byte) (int, error) {
	select {
	case b.entered <- struct{}{}:
	default:
	}
	<-b.release
	return len(p), nil
}

// Bug: /metrics was written to the client while the metric was locked. One
// scraper that did not read stopped every request that wanted to count.
func TestSlowScraperHoldsNoLock(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("x_total", "Test.")
	w := blockedWriter{make(chan struct{}, 1), make(chan struct{})}
	defer close(w.release)
	go r.WritePrometheus(w)
	<-w.entered
	counted := make(chan struct{})
	go func() { c.Inc(); close(counted) }()
	select {
	case <-counted:
	case <-time.After(5 * time.Second):
		t.Fatal("counting waits for the scraper")
	}
}
