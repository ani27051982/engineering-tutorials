// Unit tests for metrics.go: counters, gauges and counters read at scrape
// time, the histogram's quantiles and the Prometheus text format.
//
// Author: Animesh Kumar Dubey

package repl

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
	c := New(Config{Replicas: StandardReplicas(1)})
	r.NewGaugeFunc("applied", "Applied LSN.", []string{"node"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, s := range c.Status() {
			out[JoinLabelValues(s.ID)] = float64(s.Applied)
		}
		return out
	})
	if !strings.Contains(r.String(), `applied{node="replica-1"} 0`) {
		t.Fatal(r.String())
	}
	cm := c.Write("k", "v")
	c.RunFor(10 * time.Millisecond)
	if !strings.Contains(r.String(), `applied{node="replica-1"} `+formatFloat(float64(cm.LSN))) {
		t.Fatal(r.String())
	}
}

func TestHistogramVecWritesOneSeriesPerLabel(t *testing.T) {
	r := NewRegistry()
	v := r.NewHistogramVec("commit_seconds", "Commit.", []float64{0.001, 0.01}, "mode")
	v.With("quorum").Observe(0.002)
	v.With("async").Observe(0.0005)
	v.With("async").Observe(0.0005)
	out := r.String()
	for _, line := range []string{
		"# TYPE commit_seconds histogram",
		`commit_seconds_bucket{mode="async",le="0.001"} 2`,
		`commit_seconds_bucket{mode="quorum",le="0.001"} 0`,
		`commit_seconds_bucket{mode="quorum",le="0.01"} 1`,
		`commit_seconds_count{mode="async"} 2`,
	} {
		if !strings.Contains(out, line+"\n") {
			t.Fatalf("missing %q in\n%s", line, out)
		}
	}
	if strings.Count(out, "# TYPE commit_seconds") != 1 {
		t.Fatalf("one TYPE line expected:\n%s", out)
	}
	if v.With("async") != v.With("async") {
		t.Fatal("With must return the same histogram for the same labels")
	}
}

func TestGaugeWithoutLabels(t *testing.T) {
	r := NewRegistry()
	r.NewGaugeFunc("inflight", "In flight.", nil, func() map[string]float64 { return map[string]float64{"": 3} })
	if !strings.Contains(r.String(), "\ninflight 3\n") {
		t.Fatal(r.String())
	}
}

func TestCounterFuncIsWrittenAsCounter(t *testing.T) {
	r := NewRegistry()
	n := 3.0
	r.NewCounterFunc("demo_ops_total", "Ops.", []string{"shard"}, func() map[string]float64 {
		return map[string]float64{JoinLabelValues("s1"): n, JoinLabelValues("s0"): 1}
	})
	want := `# HELP demo_ops_total Ops.
# TYPE demo_ops_total counter
demo_ops_total{shard="s0"} 1
demo_ops_total{shard="s1"} 3
`
	if got := r.String(); got != want {
		t.Fatalf("got\n%s\nwant\n%s", got, want)
	}
	n = 5
	if !strings.Contains(r.String(), `demo_ops_total{shard="s1"} 5`) {
		t.Fatal("counter func not read at scrape time")
	}
}
