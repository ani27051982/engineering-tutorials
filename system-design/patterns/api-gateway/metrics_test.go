// Unit tests for metrics.go: counters, gauges, labelled histograms and the
// Prometheus text format.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"math"
	"strings"
	"testing"
	"time"
)

func TestCounterAndFormat(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("demo_total", "Demo.", "route", "code")
	c.Inc("b", "200")
	c.Add(2, "a", "503")
	want := "# HELP demo_total Demo.\n# TYPE demo_total counter\ndemo_total{route=\"a\",code=\"503\"} 2\ndemo_total{route=\"b\",code=\"200\"} 1\n"
	if got := r.String(); got != want || c.Total() != 3 {
		t.Fatalf("got\n%s", got)
	}
}

func TestLabelEscaping(t *testing.T) {
	r := NewRegistry()
	r.NewCounterVec("x_total", "X.", "path").Inc("a\"b\\c\nd")
	if !strings.Contains(r.String(), `x_total{path="a\"b\\c\nd"} 1`) {
		t.Fatal(r.String())
	}
}

func TestGaugeFunc(t *testing.T) {
	r := NewRegistry()
	r.NewGaugeFunc("g", "G.", []string{"u"}, func() map[string]float64 { return map[string]float64{JoinLabelValues("x"): 2} })
	r.NewGaugeFunc("h", "H.", nil, func() map[string]float64 { return map[string]float64{"": 7} })
	s := r.String()
	if !strings.Contains(s, "g{u=\"x\"} 2\n") || !strings.Contains(s, "\nh 7\n") {
		t.Fatal(s)
	}
}

func TestHistogramVecQuantilesAndFormat(t *testing.T) {
	r := NewRegistry()
	h := r.NewHistogramVec("lat_seconds", "Latency.", []float64{0.01, 0.1, 1}, "route")
	for i := 0; i < 90; i++ {
		h.Observe(0.005, "a")
	}
	for i := 0; i < 10; i++ {
		h.Observe(0.5, "a")
	}
	h.Observe(5, "b")
	if p50 := h.Quantile(0.5, "a"); math.Abs(p50-0.005556) > 1e-4 {
		t.Fatalf("p50 %v", p50)
	}
	if p99 := h.Quantile(0.99, "a"); p99 < 0.1 || p99 > 1 {
		t.Fatalf("p99 %v", p99)
	}
	if h.Quantile(0.5, "b") != 1 || h.Quantile(0.5, "none") != 0 || h.Count("a") != 100 {
		t.Fatal("inf bucket, empty series or count")
	}
	s := r.String()
	for _, want := range []string{
		`lat_seconds_bucket{route="a",le="0.01"} 90`,
		`lat_seconds_bucket{route="a",le="+Inf"} 100`,
		`lat_seconds_count{route="a"} 100`,
		`lat_seconds_bucket{route="b",le="1"} 0`,
	} {
		if !strings.Contains(s, want) {
			t.Errorf("missing %q", want)
		}
	}
}

func TestPercentileNearestRank(t *testing.T) {
	s := []float64{5, 1, 4, 2, 3}
	if Percentile(s, 50) != 3 || Percentile(s, 99) != 5 || Percentile(nil, 50) != 0 {
		t.Fatal("percentile")
	}
}

// stuckWriter is a scraper that has stopped reading.
type stuckWriter struct{ writing, release chan struct{} }

func (w stuckWriter) Write(p []byte) (int, error) {
	w.writing <- struct{}{}
	<-w.release
	return len(p), nil
}

func TestSlowScraperDoesNotStopRequests(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("demo_total", "Demo.", "route")
	h := r.NewHistogramVec("lat_seconds", "Latency.", nil, "route")
	c.Inc("a")
	h.Observe(0.1, "a")
	w := stuckWriter{writing: make(chan struct{}, 1000), release: make(chan struct{})}
	defer close(w.release)
	go r.WritePrometheus(w)
	<-w.writing
	counted := make(chan struct{})
	go func() {
		c.Inc("a")
		h.Observe(0.1, "a")
		close(counted)
	}()
	select {
	case <-counted:
	case <-time.After(10 * time.Second):
		t.Fatal("a request that counts something waits for the scraper to read")
	}
}

func TestCounterFunc(t *testing.T) {
	r := NewRegistry()
	r.NewCounterFunc("errors_total", "Errors.", func() float64 { return 3 })
	if want := "# HELP errors_total Errors.\n# TYPE errors_total counter\nerrors_total 3\n"; r.String() != want {
		t.Fatalf("got\n%s", r.String())
	}
}
