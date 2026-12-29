// Package metrics is a small, dependency-free metrics registry: counters,
// gauges and latency histograms with p50/p95/p99, written out in the
// Prometheus text exposition format for GET /metrics.
//
// It is deliberately tiny (no client library) so the lesson stays standard
// library only, but the output is real Prometheus text: a Prometheus server
// can scrape it, and histogram_quantile() works on the _bucket series.
//
// Author: Animesh Kumar Dubey
package metrics

import (
	"fmt"
	"io"
	"math"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// DefaultLatencyBuckets are upper bounds in seconds, from 10 us to 1 s: a
// local decision lands in the first buckets, a store round trip around
// 0.5 ms to 2 ms, a timed-out call at the timeout.
var DefaultLatencyBuckets = []float64{
	0.00001, 0.000025, 0.00005, 0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1,
}

// Registry holds every metric of one process.
type Registry struct {
	mu       sync.Mutex
	families map[string]*family
}

type family struct {
	name, help, kind string
	buckets          []float64
	series           map[string]*series // by rendered label set
}

type series struct {
	labels string // `{tenant="a"}` or ""
	value  float64
	counts []uint64 // histogram buckets (non-cumulative), +Inf last
	sum    float64
	n      uint64
}

// New returns an empty registry.
func New() *Registry { return &Registry{families: map[string]*family{}} }

// Counter is a monotonically increasing value.
type Counter struct {
	r *Registry
	s *series
}

// Gauge is a value that can go up and down.
type Gauge struct {
	r *Registry
	s *series
}

// Histogram counts observations into buckets and reports quantiles.
type Histogram struct {
	r *Registry
	f *family
	s *series
}

// labelString renders k1, v1, k2, v2 ... as {k1="v1",k2="v2"}, in the order
// given, escaping values as the text format requires. Bytes that are not
// UTF-8 are replaced: the format allows only UTF-8, and one bad label value
// would make Prometheus refuse the whole page.
func labelString(kv []string) string {
	if len(kv) == 0 {
		return ""
	}
	if len(kv)%2 != 0 {
		panic("metrics: labels must be key/value pairs")
	}
	parts := make([]string, 0, len(kv)/2)
	for i := 0; i < len(kv); i += 2 {
		v := strings.NewReplacer(`\`, `\\`, `"`, `\"`, "\n", `\n`).Replace(strings.ToValidUTF8(kv[i+1], "\uFFFD"))
		parts = append(parts, fmt.Sprintf(`%s="%s"`, kv[i], v))
	}
	return "{" + strings.Join(parts, ",") + "}"
}

func (r *Registry) get(name, help, kind string, buckets []float64, kv []string) (*family, *series) {
	r.mu.Lock()
	defer r.mu.Unlock()
	f, ok := r.families[name]
	if !ok {
		f = &family{name: name, help: help, kind: kind, buckets: buckets, series: map[string]*series{}}
		r.families[name] = f
	}
	if f.kind != kind {
		panic(fmt.Sprintf("metrics: %s registered as %s and %s", name, f.kind, kind))
	}
	ls := labelString(kv)
	s, ok := f.series[ls]
	if !ok {
		s = &series{labels: ls}
		if kind == "histogram" {
			s.counts = make([]uint64, len(f.buckets)+1)
		}
		f.series[ls] = s
	}
	return f, s
}

// Counter returns (creating if needed) the counter with these labels.
func (r *Registry) Counter(name, help string, labels ...string) Counter {
	_, s := r.get(name, help, "counter", nil, labels)
	return Counter{r, s}
}

// Gauge returns (creating if needed) the gauge with these labels.
func (r *Registry) Gauge(name, help string, labels ...string) Gauge {
	_, s := r.get(name, help, "gauge", nil, labels)
	return Gauge{r, s}
}

// Histogram returns (creating if needed) the histogram with these labels.
// buckets are upper bounds in increasing order; nil uses DefaultLatencyBuckets.
func (r *Registry) Histogram(name, help string, buckets []float64, labels ...string) Histogram {
	if buckets == nil {
		buckets = DefaultLatencyBuckets
	}
	f, s := r.get(name, help, "histogram", buckets, labels)
	return Histogram{r, f, s}
}

// Inc adds one.
func (c Counter) Inc() { c.Add(1) }

// Add adds v (must not be negative).
func (c Counter) Add(v float64) {
	if v < 0 {
		panic("metrics: counter decreased")
	}
	c.r.mu.Lock()
	c.s.value += v
	c.r.mu.Unlock()
}

// Value returns the current count.
func (c Counter) Value() float64 {
	c.r.mu.Lock()
	defer c.r.mu.Unlock()
	return c.s.value
}

// Set sets the gauge.
func (g Gauge) Set(v float64) {
	g.r.mu.Lock()
	g.s.value = v
	g.r.mu.Unlock()
}

// Value returns the gauge's value.
func (g Gauge) Value() float64 {
	g.r.mu.Lock()
	defer g.r.mu.Unlock()
	return g.s.value
}

// Observe records one value in seconds.
func (h Histogram) Observe(seconds float64) {
	h.r.mu.Lock()
	defer h.r.mu.Unlock()
	i := sort.SearchFloat64s(h.f.buckets, seconds) // first bucket with bound >= value
	h.s.counts[i]++
	h.s.sum += seconds
	h.s.n++
}

// ObserveDuration records a duration.
func (h Histogram) ObserveDuration(d time.Duration) { h.Observe(d.Seconds()) }

// Count returns how many values were observed.
func (h Histogram) Count() uint64 {
	h.r.mu.Lock()
	defer h.r.mu.Unlock()
	return h.s.n
}

// Quantile estimates the q-quantile (0 < q < 1) the way Prometheus'
// histogram_quantile does: find the bucket holding the rank, then
// interpolate linearly inside it. The answer is only as precise as the
// buckets; exact percentiles from raw samples are in Percentile.
func (h Histogram) Quantile(q float64) float64 {
	h.r.mu.Lock()
	defer h.r.mu.Unlock()
	return h.quantile(q)
}

// quantile is Quantile for a caller that already holds the registry's lock.
func (h Histogram) quantile(q float64) float64 {
	if h.s.n == 0 {
		return math.NaN()
	}
	rank := q * float64(h.s.n)
	var cum float64
	lower := 0.0
	for i, c := range h.s.counts {
		upper := math.Inf(1)
		if i < len(h.f.buckets) {
			upper = h.f.buckets[i]
		}
		if cum+float64(c) >= rank && c > 0 {
			if math.IsInf(upper, 1) {
				return lower // the highest finite bound, like Prometheus
			}
			return lower + (upper-lower)*(rank-cum)/float64(c)
		}
		cum += float64(c)
		lower = upper
	}
	return lower
}

// WriteText writes every metric in the Prometheus text format, families
// and series sorted so the output is stable. Histograms also get a
// <name>_quantile gauge family with p50, p95 and p99 so a human reading
// /metrics with curl sees the percentiles without running PromQL. The page is
// built in memory under the lock and written after it, so a slow reader
// holds up nobody.
func (r *Registry) WriteText(w io.Writer) error {
	_, err := io.WriteString(w, r.text())
	return err
}

func (r *Registry) text() string {
	r.mu.Lock()
	defer r.mu.Unlock()
	names := make([]string, 0, len(r.families))
	for n := range r.families {
		names = append(names, n)
	}
	sort.Strings(names)
	var b strings.Builder
	for _, n := range names {
		f := r.families[n]
		keys := make([]string, 0, len(f.series))
		for k := range f.series {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		fmt.Fprintf(&b, "# HELP %s %s\n# TYPE %s %s\n", f.name, f.help, f.name, f.kind)
		for _, k := range keys {
			s := f.series[k]
			if f.kind != "histogram" {
				fmt.Fprintf(&b, "%s%s %s\n", f.name, s.labels, num(s.value))
				continue
			}
			var cum uint64
			for i, c := range s.counts {
				cum += c
				le := "+Inf"
				if i < len(f.buckets) {
					le = num(f.buckets[i])
				}
				fmt.Fprintf(&b, "%s_bucket%s %d\n", f.name, withLabel(s.labels, "le", le), cum)
			}
			fmt.Fprintf(&b, "%s_sum%s %s\n%s_count%s %d\n", f.name, s.labels, num(s.sum), f.name, s.labels, s.n)
		}
		if f.kind == "histogram" {
			fmt.Fprintf(&b, "# HELP %s_quantile Estimated quantiles of %s (from the buckets).\n# TYPE %s_quantile gauge\n",
				f.name, f.name, f.name)
			for _, k := range keys {
				h := Histogram{r, f, f.series[k]}
				for _, q := range []float64{0.5, 0.95, 0.99} {
					v := h.quantile(q)
					if math.IsNaN(v) {
						continue
					}
					fmt.Fprintf(&b, "%s_quantile%s %s\n", f.name, withLabel(k, "quantile", num(q)), estimate(v))
				}
			}
		}
	}
	return b.String()
}

func withLabel(labels, k, v string) string {
	extra := fmt.Sprintf(`%s="%s"`, k, v)
	if labels == "" {
		return "{" + extra + "}"
	}
	return labels[:len(labels)-1] + "," + extra + "}"
}

func num(v float64) string { return strconv.FormatFloat(v, 'g', -1, 64) }

// estimate prints an interpolated quantile with 6 significant digits, so
// 8.5e-05 does not come out as 8.499999999999997e-05.
func estimate(v float64) string { return strconv.FormatFloat(v, 'g', 6, 64) }

// Percentile returns the exact q-quantile (0..1) of samples using the
// nearest-rank method. It sorts a copy, so the caller's slice is untouched.
func Percentile(samples []time.Duration, q float64) time.Duration {
	if len(samples) == 0 {
		return 0
	}
	s := append([]time.Duration(nil), samples...)
	sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
	rank := int(math.Ceil(q * float64(len(s))))
	if rank < 1 {
		rank = 1
	}
	return s[rank-1]
}

// Percentiles returns p50, p95 and p99 of samples (sorted once).
func Percentiles(samples []time.Duration) (p50, p95, p99 time.Duration) {
	if len(samples) == 0 {
		return 0, 0, 0
	}
	s := append([]time.Duration(nil), samples...)
	sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
	at := func(q float64) time.Duration {
		rank := int(math.Ceil(q * float64(len(s))))
		return s[max(rank, 1)-1]
	}
	return at(0.5), at(0.95), at(0.99)
}
