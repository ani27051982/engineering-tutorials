// Unit tests for metrics.go: counters, gauges read at scrape time, the
// histogram and the Prometheus text format.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"math"
	"strings"
	"testing"
)

func TestCounterVecAndPrometheusFormat(t *testing.T) {
	r := NewRegistry()
	r.NewGaugeFunc("z_gauge", "Last by name.", nil, func() map[string]float64 { return map[string]float64{"": 3} })
	c := r.NewCounterVec("demo_requests_total", "Requests.", "region", "code")
	c.Inc("b", "200")
	c.Inc("a", "200")
	c.Add(2, "a", "503")
	if c.Value("a", "503") != 2 {
		t.Fatalf("value %v", c.Value("a", "503"))
	}
	want := `# HELP demo_requests_total Requests.
# TYPE demo_requests_total counter
demo_requests_total{region="a",code="200"} 1
demo_requests_total{region="a",code="503"} 2
demo_requests_total{region="b",code="200"} 1
# HELP z_gauge Last by name.
# TYPE z_gauge gauge
z_gauge 3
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

func TestHistogramBucketsAreCumulative(t *testing.T) {
	r := NewRegistry()
	h := r.NewHistogram("lat_seconds", "Latency.")
	h.Observe(0.001) // a bound belongs to its own bucket
	h.Observe(0.04)
	h.Observe(60)
	out := r.String()
	for _, line := range []string{"# TYPE lat_seconds histogram", `lat_seconds_bucket{le="0.001"} 1`, `lat_seconds_bucket{le="0.025"} 1`,
		`lat_seconds_bucket{le="0.05"} 2`, `lat_seconds_bucket{le="10"} 2`, `lat_seconds_bucket{le="+Inf"} 3`, `lat_seconds_sum 60.041`, `lat_seconds_count 3`} {
		if !strings.Contains(out, line+"\n") {
			t.Errorf("missing %q in\n%s", line, out)
		}
	}
}

func TestGaugeFuncIsReadAtScrapeTime(t *testing.T) {
	r := NewRegistry()
	age := math.Inf(1)
	r.NewGaugeFunc("age_seconds", "Age.", []string{"region"}, func() map[string]float64 {
		return map[string]float64{JoinLabelValues("eu"): age, JoinLabelValues("ap"): 1.5}
	})
	if !strings.Contains(r.String(), "age_seconds{region=\"ap\"} 1.5\nage_seconds{region=\"eu\"} +Inf\n") {
		t.Fatal(r.String())
	}
	age = 2
	if !strings.Contains(r.String(), `age_seconds{region="eu"} 2`) {
		t.Fatal("not read again at the second scrape")
	}
}

func TestPercentileNearestRank(t *testing.T) {
	s := []float64{5, 1, 4, 2, 3, 10, 9, 8, 7, 6}
	if Percentile(s, 50) != 5 || Percentile(s, 90) != 9 || Percentile(s, 99) != 10 || Percentile(s, 0) != 1 || Percentile(s, 200) != 10 {
		t.Fatalf("p50 %v p90 %v p99 %v", Percentile(s, 50), Percentile(s, 90), Percentile(s, 99))
	}
	if Percentile(nil, 50) != 0 {
		t.Fatal("empty")
	}
}
