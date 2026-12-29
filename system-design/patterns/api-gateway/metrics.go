// A small metrics module: labelled counters, gauges read at scrape time and
// latency histograms (with labels, so every route gets its own) that report
// p50/p95/p99, written in the Prometheus text exposition format for
// GET /metrics.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"bytes"
	"fmt"
	"io"
	"math"
	"sort"
	"strconv"
	"strings"
	"sync"
)

type collector interface {
	metricName() string
	write(w io.Writer)
}

// Registry holds metrics and writes them in Prometheus text format. Output
// is sorted by metric name and then by label values, so two scrapes of the
// same state are byte-for-byte equal.
type Registry struct {
	mu    sync.Mutex
	items []collector
}

// NewRegistry creates an empty registry.
func NewRegistry() *Registry { return &Registry{} }

func (r *Registry) register(c collector) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.items = append(r.items, c)
}

// WritePrometheus writes every metric in the text exposition format. The
// text is built first and written afterwards, with no lock held: a scraper
// that reads slowly must not stop the requests that want to count something.
func (r *Registry) WritePrometheus(w io.Writer) {
	r.mu.Lock()
	items := append([]collector(nil), r.items...)
	r.mu.Unlock()
	sort.SliceStable(items, func(i, j int) bool { return items[i].metricName() < items[j].metricName() })
	var buf bytes.Buffer
	for _, c := range items {
		c.write(&buf)
	}
	_, _ = w.Write(buf.Bytes())
}

// String returns the whole exposition.
func (r *Registry) String() string {
	var sb strings.Builder
	r.WritePrometheus(&sb)
	return sb.String()
}

// CounterVec is a counter with labels.
type CounterVec struct {
	name, help string
	labels     []string
	mu         sync.Mutex
	values     map[string]float64
}

// NewCounterVec creates and registers a counter.
func (r *Registry) NewCounterVec(name, help string, labels ...string) *CounterVec {
	c := &CounterVec{name: name, help: help, labels: labels, values: map[string]float64{}}
	r.register(c)
	return c
}

func joinLabels(values []string) string { return strings.Join(values, "\x00") }

// JoinLabelValues builds the map key a GaugeFunc's read function returns.
func JoinLabelValues(values ...string) string { return joinLabels(values) }

// Add adds delta (never negative) for the given label values.
func (c *CounterVec) Add(delta float64, labelValues ...string) {
	if delta < 0 {
		panic("gateway: counters only go up")
	}
	if len(labelValues) != len(c.labels) {
		panic(fmt.Sprintf("gateway: %s wants %d label values, got %d", c.name, len(c.labels), len(labelValues)))
	}
	c.mu.Lock()
	c.values[joinLabels(labelValues)] += delta
	c.mu.Unlock()
}

// Inc adds one.
func (c *CounterVec) Inc(labelValues ...string) { c.Add(1, labelValues...) }

// Value returns the current value for the label values (0 if never set).
func (c *CounterVec) Value(labelValues ...string) float64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.values[joinLabels(labelValues)]
}

// Total returns the sum over every label combination.
func (c *CounterVec) Total() float64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	t := 0.0
	for _, v := range c.values {
		t += v
	}
	return t
}

func (c *CounterVec) metricName() string { return c.name }

func (c *CounterVec) write(w io.Writer) {
	c.mu.Lock()
	defer c.mu.Unlock()
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s counter\n", c.name, c.help, c.name)
	for _, k := range sortedKeys(c.values) {
		fmt.Fprintf(w, "%s%s %s\n", c.name, labelString(c.labels, strings.Split(k, "\x00")), formatFloat(c.values[k]))
	}
}

// GaugeFunc is a gauge computed at scrape time (in-flight requests, breaker
// state), so it can never drift from the live value.
type GaugeFunc struct {
	name, help string
	kind       string // gauge, or counter for a count that is kept elsewhere
	labels     []string
	read       func() map[string]float64
}

// NewGaugeFunc registers a gauge. read returns values keyed by
// JoinLabelValues(label values...).
func (r *Registry) NewGaugeFunc(name, help string, labels []string, read func() map[string]float64) *GaugeFunc {
	g := &GaugeFunc{name: name, help: help, kind: "gauge", labels: labels, read: read}
	r.register(g)
	return g
}

// NewCounterFunc registers a counter without labels whose value is kept
// elsewhere and read at scrape time.
func (r *Registry) NewCounterFunc(name, help string, read func() float64) {
	r.register(&GaugeFunc{name: name, help: help, kind: "counter", read: func() map[string]float64 {
		return map[string]float64{"": read()}
	}})
}

func (g *GaugeFunc) metricName() string { return g.name }

func (g *GaugeFunc) write(w io.Writer) {
	values := g.read()
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s %s\n", g.name, g.help, g.name, g.kind)
	for _, k := range sortedKeys(values) {
		fmt.Fprintf(w, "%s%s %s\n", g.name, labelString(g.labels, strings.Split(k, "\x00")), formatFloat(values[k]))
	}
}

// DefaultLatencyBuckets are upper bounds in seconds, from 0.1 ms to 10 s.
// The low buckets matter here: gateway overhead is measured in microseconds.
var DefaultLatencyBuckets = []float64{0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10}

type histData struct {
	counts []uint64 // per bucket, last one is +Inf
	sum    float64
	count  uint64
}

// HistogramVec is a latency histogram with labels (one series per route).
// It cannot give an exact p99 (it only knows the bucket of each
// observation) but it is fixed size and can be summed over many gateway
// instances, which exact percentiles cannot. Quantile uses the same linear
// interpolation as PromQL's histogram_quantile.
type HistogramVec struct {
	name, help string
	labels     []string
	bounds     []float64
	mu         sync.Mutex
	series     map[string]*histData
}

// NewHistogramVec creates and registers a histogram; nil buckets means
// DefaultLatencyBuckets.
func (r *Registry) NewHistogramVec(name, help string, buckets []float64, labels ...string) *HistogramVec {
	if buckets == nil {
		buckets = DefaultLatencyBuckets
	}
	b := append([]float64(nil), buckets...)
	sort.Float64s(b)
	h := &HistogramVec{name: name, help: help, labels: labels, bounds: b, series: map[string]*histData{}}
	r.register(h)
	return h
}

// Observe records one value (seconds for latency).
func (h *HistogramVec) Observe(v float64, labelValues ...string) {
	if len(labelValues) != len(h.labels) {
		panic(fmt.Sprintf("gateway: %s wants %d label values, got %d", h.name, len(h.labels), len(labelValues)))
	}
	i := sort.SearchFloat64s(h.bounds, v)
	k := joinLabels(labelValues)
	h.mu.Lock()
	s := h.series[k]
	if s == nil {
		s = &histData{counts: make([]uint64, len(h.bounds)+1)}
		h.series[k] = s
	}
	s.counts[i]++
	s.sum += v
	s.count++
	h.mu.Unlock()
}

// Count returns the number of observations for the label values.
func (h *HistogramVec) Count(labelValues ...string) uint64 {
	h.mu.Lock()
	defer h.mu.Unlock()
	if s := h.series[joinLabels(labelValues)]; s != nil {
		return s.count
	}
	return 0
}

// Quantile estimates the q-quantile (0 < q < 1) of one series. It returns 0
// with no observations and the largest finite bound when the quantile falls
// in the +Inf bucket, as histogram_quantile does.
func (h *HistogramVec) Quantile(q float64, labelValues ...string) float64 {
	h.mu.Lock()
	defer h.mu.Unlock()
	s := h.series[joinLabels(labelValues)]
	if s == nil || s.count == 0 {
		return 0
	}
	rank := q * float64(s.count)
	var cum uint64
	for i, c := range s.counts {
		if float64(cum+c) >= rank && c > 0 {
			if i == len(h.bounds) {
				return h.bounds[len(h.bounds)-1]
			}
			lower := 0.0
			if i > 0 {
				lower = h.bounds[i-1]
			}
			return lower + (h.bounds[i]-lower)*(rank-float64(cum))/float64(c)
		}
		cum += c
	}
	return h.bounds[len(h.bounds)-1]
}

func (h *HistogramVec) metricName() string { return h.name }

func (h *HistogramVec) write(w io.Writer) {
	h.mu.Lock()
	defer h.mu.Unlock()
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s histogram\n", h.name, h.help, h.name)
	for _, k := range sortedKeys(h.series) {
		s := h.series[k]
		values := strings.Split(k, "\x00")
		if len(h.labels) == 0 {
			values = nil
		}
		bucketLabels := func(le string) string {
			return labelString(append(append([]string(nil), h.labels...), "le"), append(append([]string(nil), values...), le))
		}
		var cum uint64
		for i, b := range h.bounds {
			cum += s.counts[i]
			fmt.Fprintf(w, "%s_bucket%s %d\n", h.name, bucketLabels(formatFloat(b)), cum)
		}
		cum += s.counts[len(h.bounds)]
		fmt.Fprintf(w, "%s_bucket%s %d\n", h.name, bucketLabels("+Inf"), cum)
		ls := labelString(h.labels, values)
		fmt.Fprintf(w, "%s_sum%s %s\n%s_count%s %d\n", h.name, ls, formatFloat(s.sum), h.name, ls, s.count)
	}
}

// Percentile returns the exact p-th percentile (0-100) of samples using the
// nearest-rank method. samples is sorted in place. The simulation and the
// load test keep every sample, so they use this instead of a histogram.
func Percentile(samples []float64, p float64) float64 {
	if len(samples) == 0 {
		return 0
	}
	sort.Float64s(samples)
	rank := int(math.Ceil(p / 100 * float64(len(samples))))
	if rank < 1 {
		rank = 1
	}
	if rank > len(samples) {
		rank = len(samples)
	}
	return samples[rank-1]
}

func sortedKeys[V any](m map[string]V) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}

func labelString(names, values []string) string {
	if len(names) == 0 {
		return ""
	}
	parts := make([]string, len(names))
	for i, n := range names {
		v := ""
		if i < len(values) {
			v = values[i]
		}
		parts[i] = n + `="` + escapeLabel(v) + `"`
	}
	return "{" + strings.Join(parts, ",") + "}"
}

// escapeLabel escapes backslash, double quote and newline, the three
// characters the text format reserves inside label values.
func escapeLabel(s string) string {
	return strings.NewReplacer(`\`, `\\`, `"`, `\"`, "\n", `\n`).Replace(s)
}

func formatFloat(v float64) string {
	if math.IsInf(v, +1) {
		return "+Inf"
	}
	return strconv.FormatFloat(v, 'g', -1, 64)
}
