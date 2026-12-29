// Unit tests for the small Prometheus-style metrics registry.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"math"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestCountersGaugesAndHistogramText(t *testing.T) {
	reg := NewRegistry()
	c := reg.NewCounterVec("shed_total", "Shed.", "class", "reason")
	c.Inc("normal", "deadline")
	c.Add(2, "retry", `odd"value`)
	reg.NewGaugeFunc("busy", "Busy.", []string{"shard"}, func() map[string]float64 {
		return map[string]float64{JoinLabelValues("0"): 3}
	})
	h := reg.NewHistogram("lat_seconds", "Latency.", []float64{0.01, 0.1})
	h.Observe(0.005)
	h.Observe(0.05)
	h.Observe(5)
	out := reg.String()
	for _, want := range []string{
		"# TYPE shed_total counter",
		`shed_total{class="normal",reason="deadline"} 1`,
		`shed_total{class="retry",reason="odd\"value"} 2`,
		`busy{shard="0"} 3`,
		`lat_seconds_bucket{le="0.01"} 1`,
		`lat_seconds_bucket{le="0.1"} 2`,
		`lat_seconds_bucket{le="+Inf"} 3`,
		"lat_seconds_count 3",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("missing %q in\n%s", want, out)
		}
	}
	if c.Value("normal", "deadline") != 1 || c.Total() != 3 || h.Count() != 3 {
		t.Fatal("counter or histogram totals wrong")
	}
}

func TestHistogramVecWritesOneSeriesPerLabel(t *testing.T) {
	reg := NewRegistry()
	h := reg.NewHistogramVec("http_request_duration_seconds", "Latency.", "route", []float64{0.01, 0.1})
	h.With("search").Observe(0.005)
	h.With("search").Observe(0.05)
	h.With("menu").Observe(1)
	out := reg.String()
	for _, want := range []string{
		"# TYPE http_request_duration_seconds histogram",
		`http_request_duration_seconds_bucket{route="search",le="0.01"} 1`,
		`http_request_duration_seconds_bucket{route="search",le="+Inf"} 2`,
		`http_request_duration_seconds_bucket{route="menu",le="0.1"} 0`,
		`http_request_duration_seconds_count{route="menu"} 1`,
	} {
		if !strings.Contains(out, want) {
			t.Errorf("missing %q in\n%s", want, out)
		}
	}
	if got := h.Labels(); len(got) != 2 || got[0] != "menu" {
		t.Fatalf("labels %v", got)
	}
}

func TestHistogramQuantileInterpolates(t *testing.T) {
	h := NewHistogram("x", "x", []float64{1, 2})
	if h.Quantile(0.5) != 0 {
		t.Fatal("empty histogram")
	}
	for i := 0; i < 4; i++ {
		h.Observe(1.5) // all in (1, 2]
	}
	if q := h.Quantile(0.5); math.Abs(q-1.5) > 1e-9 {
		t.Fatalf("p50 = %v, want 1.5", q)
	}
	h.Observe(100)
	if q := h.Quantile(0.99); q != 2 {
		t.Fatalf("a quantile in +Inf returns the largest bound, got %v", q)
	}
}

func TestPercentileNearestRank(t *testing.T) {
	s := []float64{5, 1, 4, 2, 3}
	if Percentile(s, 50) != 3 || Percentile(s, 100) != 5 || Percentile(s, 1) != 1 {
		t.Fatal("nearest rank")
	}
	if Percentile(nil, 99) != 0 {
		t.Fatal("empty")
	}
}

type blockingWriter struct {
	once             sync.Once
	entered, release chan struct{}
}

func (w *blockingWriter) Write(b []byte) (int, error) {
	w.once.Do(func() { close(w.entered) })
	<-w.release
	return len(b), nil
}

// A scraper that does not read its answer must not stop the requests that
// count on the same metrics.
func TestSlowScraperDoesNotBlockCounters(t *testing.T) {
	reg := NewRegistry()
	c := reg.NewCounterVec("c_total", "C.", "l")
	c.Inc("a")
	w := &blockingWriter{entered: make(chan struct{}), release: make(chan struct{})}
	scraped, counted := make(chan struct{}), make(chan struct{})
	go func() { reg.WritePrometheus(w); close(scraped) }()
	<-w.entered
	go func() { c.Inc("a"); close(counted) }()
	select {
	case <-counted:
	case <-time.After(10 * time.Second):
		t.Error("a counter waits for the scraper")
	}
	close(w.release)
	<-scraped
}
