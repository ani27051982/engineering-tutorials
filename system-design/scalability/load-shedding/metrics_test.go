// Unit tests for the small Prometheus-style metrics registry.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"math"
	"strings"
	"testing"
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
