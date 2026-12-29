// Unit tests for metrics.go: counters, gauges, the histogram's quantiles
// and the Prometheus text format.
//
// Author: Animesh Kumar Dubey

package breaker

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
	clock := NewManualClock(Epoch)
	cfg := DefaultConfig("dep")
	cfg.Clock = clock
	b := MustNew(cfg)
	r.NewGaugeFunc("state", "State.", []string{"breaker", "state"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, st := range AllStates {
			v := 0.0
			if b.State() == st {
				v = 1
			}
			out[JoinLabelValues(b.Name(), st.String())] = v
		}
		return out
	})
	if !strings.Contains(r.String(), `state{breaker="dep",state="closed"} 1`) {
		t.Fatal(r.String())
	}
	for i := 0; i < 20; i++ {
		p, _ := b.Acquire()
		p.Done(errTest)
	}
	if !strings.Contains(r.String(), `state{breaker="dep",state="open"} 1`) || !strings.Contains(r.String(), `state{breaker="dep",state="closed"} 0`) {
		t.Fatal(r.String())
	}
}

func TestGaugeWithoutLabels(t *testing.T) {
	r := NewRegistry()
	r.NewGaugeFunc("inflight", "In flight.", nil, func() map[string]float64 { return map[string]float64{"": 3} })
	if !strings.Contains(r.String(), "\ninflight 3\n") {
		t.Fatal(r.String())
	}
}

// blockedWriter stands for a scraper that stops reading.
type blockedWriter struct{ entered, release chan struct{} }

func (b *blockedWriter) Write(p []byte) (int, error) {
	select {
	case b.entered <- struct{}{}:
	default:
	}
	<-b.release
	return len(p), nil
}

// Bug: metrics were written to the client while their lock was held, so one
// scraper that stopped reading blocked every request that counts something.
func TestSlowScraperDoesNotBlockCounting(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("a_total", "A.")
	h := r.NewHistogram("b_seconds", "B.", nil)
	bw := &blockedWriter{entered: make(chan struct{}, 1), release: make(chan struct{})}
	defer close(bw.release)
	go r.WritePrometheus(bw)
	<-bw.entered
	done := make(chan struct{})
	go func() {
		c.Inc()
		h.Observe(1)
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(20 * time.Second):
		t.Fatal("Inc waits for a scraper that does not read")
	}
}
