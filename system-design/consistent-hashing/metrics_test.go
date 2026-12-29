// Unit tests for metrics.go: counters, gauges, the histogram's quantiles
// and the Prometheus text format (the module is shared in spirit with the
// load-balancing lesson).
//
// Author: Animesh Kumar Dubey

package chash

import (
	"math"
	"strings"
	"testing"
	"time"
)

func TestCounterVecAndPrometheusFormat(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("demo_requests_total", "Requests.", "backend", "code")
	c.Inc("b", "200")
	c.Inc("a", "200")
	c.Add(2, "a", "503")
	if c.Value("a", "503") != 2 || c.Total() != 4 {
		t.Fatalf("value %v total %v", c.Value("a", "503"), c.Total())
	}
	want := `# HELP demo_requests_total Requests.
# TYPE demo_requests_total counter
demo_requests_total{backend="a",code="200"} 1
demo_requests_total{backend="a",code="503"} 2
demo_requests_total{backend="b",code="200"} 1
`
	if got := r.String(); got != want {
		t.Fatalf("got\n%s\nwant\n%s", got, want)
	}
}

func TestLabelValuesAreEscaped(t *testing.T) {
	r := NewRegistry()
	r.NewCounterVec("x_total", "X.", "path").Inc("a\"b\\c\nd")
	if !strings.Contains(r.String(), `x_total{path="a\"b\\c\nd"} 1`) {
		t.Fatalf("not escaped:\n%s", r.String())
	}
}

func TestCounterRejectsNegativeAndWrongLabels(t *testing.T) {
	c := NewRegistry().NewCounterVec("y_total", "Y.", "a")
	for _, f := range []func(){func() { c.Add(-1, "x") }, func() { c.Inc() }} {
		func() {
			defer func() {
				if recover() == nil {
					t.Fatal("expected a panic")
				}
			}()
			f()
		}()
	}
}

func TestHistogramBucketsAndQuantiles(t *testing.T) {
	r := NewRegistry()
	h := r.NewHistogram("lat_seconds", "Latency.", []float64{0.01, 0.1, 1})
	for i := 0; i < 90; i++ {
		h.Observe(0.005) // 90 fast
	}
	for i := 0; i < 9; i++ {
		h.Observe(0.05) // 9 medium
	}
	h.Observe(5) // 1 in +Inf
	out := r.String()
	for _, line := range []string{
		`lat_seconds_bucket{le="0.01"} 90`, `lat_seconds_bucket{le="0.1"} 99`,
		`lat_seconds_bucket{le="1"} 99`, `lat_seconds_bucket{le="+Inf"} 100`, `lat_seconds_count 100`,
	} {
		if !strings.Contains(out, line+"\n") {
			t.Fatalf("missing %q in\n%s", line, out)
		}
	}
	// p50 falls inside the first bucket: 0 + 0.01 * 50/90.
	if got := h.Quantile(0.5); math.Abs(got-0.01*50/90) > 1e-12 {
		t.Fatalf("p50 = %v", got)
	}
	// p95 is in (0.01, 0.1]: 0.01 + 0.09 * (95-90)/9.
	if got := h.Quantile(0.95); math.Abs(got-(0.01+0.09*5/9)) > 1e-12 {
		t.Fatalf("p95 = %v", got)
	}
	// p99 is exactly the top of the 0.1 bucket; p999 lands in +Inf and
	// reports the largest finite bound, as histogram_quantile does.
	if got := h.Quantile(0.99); math.Abs(got-0.1) > 1e-12 {
		t.Fatalf("p99 = %v", got)
	}
	if got := h.Quantile(0.999); got != 1 {
		t.Fatalf("p99.9 = %v", got)
	}
	if NewHistogram("e", "E.", nil).Quantile(0.5) != 0 {
		t.Fatal("empty histogram should report 0")
	}
}

func TestPercentileNearestRank(t *testing.T) {
	s := []float64{5, 1, 4, 2, 3, 10, 9, 8, 7, 6}
	if Percentile(s, 50) != 5 || Percentile(s, 90) != 9 || Percentile(s, 99) != 10 || Percentile(s, 0) != 1 {
		t.Fatalf("p50 %v p90 %v p99 %v", Percentile(s, 50), Percentile(s, 90), Percentile(s, 99))
	}
	if Percentile(nil, 50) != 0 {
		t.Fatal("empty")
	}
}

func TestGaugeFuncIsReadAtScrapeTime(t *testing.T) {
	r := NewRegistry()
	ring := NewRing(10, "a")
	r.NewGaugeFunc("nodes", "Nodes.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(ring.Len())}
	})
	if !strings.Contains(r.String(), "nodes 1\n") {
		t.Fatal(r.String())
	}
	_ = ring.Add("b")
	if !strings.Contains(r.String(), "nodes 2\n") {
		t.Fatal(r.String())
	}
}

// slowWriter is a scraper that has stopped reading.
type slowWriter struct{ entered, release chan struct{} }

func (s slowWriter) Write(b []byte) (int, error) {
	close(s.entered)
	<-s.release
	return len(b), nil
}

// The metrics used to be written to the client one line at a time with the
// counter's lock held, so one scraper that stopped reading stopped every
// request that wanted to count something.
func TestASlowScraperDoesNotBlockCounting(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("demo_total", "Demo.", "node")
	h := r.NewHistogram("demo_seconds", "Demo.", nil)
	c.Inc("a")
	w := slowWriter{make(chan struct{}), make(chan struct{})}
	scraped := make(chan struct{})
	go func() { r.WritePrometheus(w); close(scraped) }()
	<-w.entered
	counted := make(chan struct{})
	go func() { c.Inc("a"); h.Observe(1); close(counted) }()
	select {
	case <-counted:
	case <-time.After(10 * time.Second):
		t.Error("counting waits for the scraper")
	}
	close(w.release)
	<-scraped
}
