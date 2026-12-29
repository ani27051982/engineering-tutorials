// Unit tests for the metrics registry and its Prometheus text output.
//
// Author: Animesh Kumar Dubey

package metrics

import (
	"io"
	"math"
	"strconv"
	"strings"
	"testing"
	"time"
	"unicode/utf8"
)

func TestCountersAndGaugesInPrometheusText(t *testing.T) {
	r := New()
	r.Counter("requests_total", "Requests.", "tenant", "a", "decision", "allowed").Add(3)
	r.Counter("requests_total", "Requests.", "tenant", "a", "decision", "limited").Inc()
	r.Gauge("breaker_state", "Breaker.").Set(1)
	var b strings.Builder
	if err := r.WriteText(&b); err != nil {
		t.Fatal(err)
	}
	want := `# HELP breaker_state Breaker.
# TYPE breaker_state gauge
breaker_state 1
# HELP requests_total Requests.
# TYPE requests_total counter
requests_total{tenant="a",decision="allowed"} 3
requests_total{tenant="a",decision="limited"} 1
`
	if b.String() != want {
		t.Fatalf("got\n%s\nwant\n%s", b.String(), want)
	}
}

func TestLabelValuesAreEscaped(t *testing.T) {
	r := New()
	r.Counter("x_total", "X.", "tenant", `a"b\c`).Inc()
	var b strings.Builder
	_ = r.WriteText(&b)
	if !strings.Contains(b.String(), `x_total{tenant="a\"b\\c"} 1`) {
		t.Fatalf("not escaped:\n%s", b.String())
	}
}

func TestHistogramBucketsAreCumulativeAndQuantilesInterpolate(t *testing.T) {
	r := New()
	h := r.Histogram("lat_seconds", "Latency.", []float64{0.001, 0.01, 0.1})
	for i := 0; i < 90; i++ {
		h.Observe(0.0005) // first bucket
	}
	for i := 0; i < 9; i++ {
		h.Observe(0.005) // second bucket
	}
	h.Observe(0.5) // +Inf
	var b strings.Builder
	_ = r.WriteText(&b)
	for _, line := range []string{
		`lat_seconds_bucket{le="0.001"} 90`, `lat_seconds_bucket{le="0.01"} 99`, `lat_seconds_bucket{le="0.1"} 99`,
		`lat_seconds_bucket{le="+Inf"} 100`, `lat_seconds_count 100`, `lat_seconds_quantile{quantile="0.5"}`,
	} {
		if !strings.Contains(b.String(), line) {
			t.Fatalf("missing %q in\n%s", line, b.String())
		}
	}
	if q := h.Quantile(0.5); math.Abs(q-0.000556) > 1e-5 { // rank 50 of 90 in [0, 1ms]
		t.Fatalf("p50 = %v", q)
	}
	if q := h.Quantile(0.95); q <= 0.001 || q > 0.01 {
		t.Fatalf("p95 = %v, want inside the second bucket", q)
	}
	if q := h.Quantile(0.999); q != 0.1 {
		t.Fatalf("p99.9 = %v, want the highest finite bound", q)
	}
	if h.Count() != 100 {
		t.Fatalf("count %d", h.Count())
	}
}

func TestEmptyHistogramHasNoQuantileLines(t *testing.T) {
	r := New()
	h := r.Histogram("lat_seconds", "Latency.", nil)
	if !math.IsNaN(h.Quantile(0.5)) {
		t.Fatal("quantile of nothing")
	}
	var b strings.Builder
	_ = r.WriteText(&b)
	if strings.Contains(b.String(), `quantile="`) {
		t.Fatalf("quantile lines for an empty histogram:\n%s", b.String())
	}
}

func TestPercentilesNearestRank(t *testing.T) {
	var s []time.Duration
	for i := 100; i >= 1; i-- {
		s = append(s, time.Duration(i)*time.Millisecond)
	}
	p50, p95, p99 := Percentiles(s)
	if p50 != 50*time.Millisecond || p95 != 95*time.Millisecond || p99 != 99*time.Millisecond {
		t.Fatalf("p50 %v p95 %v p99 %v", p50, p95, p99)
	}
	if Percentile(s, 1) != 100*time.Millisecond || s[0] != 100*time.Millisecond {
		t.Fatal("max wrong or input reordered")
	}
}

func TestCounterRejectsNegative(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Fatal("no panic")
		}
	}()
	New().Counter("c_total", "C.").Add(-1)
}

// One byte that is not UTF-8 would make Prometheus refuse the whole page.
func TestLabelValuesAreValidUTF8(t *testing.T) {
	r := New()
	r.Counter("x_total", "X.", "tenant", "a\xff\xfeb").Inc()
	var b strings.Builder
	_ = r.WriteText(&b)
	if !utf8.ValidString(b.String()) || !strings.Contains(b.String(), "x_total{tenant=\"a\uFFFDb\"} 1") {
		t.Fatalf("got %q", b.String())
	}
}

// Writing the page used to read a histogram's series after the lock was
// gone. A new label set at that moment crashed the process ("concurrent map
// read and map write"); the race detector sees it even when it does not.
func TestWriteTextWhileHistogramSeriesAreCreated(t *testing.T) {
	r := New()
	r.Histogram("lat_seconds", "Latency.", nil, "route", "0").Observe(0.001)
	done := make(chan struct{})
	go func() {
		defer close(done)
		for i := 1; i <= 500; i++ {
			r.Histogram("lat_seconds", "Latency.", nil, "route", strconv.Itoa(i)).Observe(0.001)
		}
	}()
	for running := true; running; {
		select {
		case <-done:
			running = false
		default:
			_ = r.WriteText(io.Discard)
		}
	}
}
