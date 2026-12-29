// A small metrics module: labelled counters, gauges read at scrape time and
// a latency histogram, written in the Prometheus text exposition format for
// GET /metrics. It is the module of ../stampede-protection without the
// parts that this lesson does not use.
//
// Author: Animesh Kumar Dubey

package crossregion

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

// collector is anything the registry can write out.
type collector interface {
	metricName() string
	write(w io.Writer)
}

// Registry holds metrics and writes them in Prometheus text format.
//
// Output is sorted by metric name and then by label values, so two scrapes
// of the same state are byte-for-byte equal, which keeps tests simple.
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

// WritePrometheus writes every metric in the text exposition format
// (https://prometheus.io/docs/instrumenting/exposition_formats/). It builds
// the text first and writes it in one piece without any lock: a client that
// reads slowly must not hold up the requests that count something.
func (r *Registry) WritePrometheus(w io.Writer) {
	r.mu.Lock()
	items := append([]collector(nil), r.items...)
	r.mu.Unlock()
	sort.SliceStable(items, func(i, j int) bool { return items[i].metricName() < items[j].metricName() })
	var text bytes.Buffer
	for _, c := range items {
		c.write(&text)
	}
	_, _ = w.Write(text.Bytes())
}

// String returns the whole exposition, handy in tests and logs.
func (r *Registry) String() string {
	var sb strings.Builder
	r.WritePrometheus(&sb)
	return sb.String()
}

// CounterVec is a counter with labels, such as reads by region and source.
type CounterVec struct {
	name, help string
	labels     []string
	mu         sync.Mutex
	values     map[string]float64 // joined label values -> value
}

// NewCounterVec creates and registers a counter.
func (r *Registry) NewCounterVec(name, help string, labels ...string) *CounterVec {
	c := &CounterVec{name: name, help: help, labels: labels, values: map[string]float64{}}
	r.register(c)
	return c
}

func joinLabels(values []string) string { return strings.Join(values, "\x00") }

// Add adds delta (which must not be negative) for the given label values.
func (c *CounterVec) Add(delta float64, labelValues ...string) {
	if delta < 0 {
		panic("crossregion: counters only go up")
	}
	if len(labelValues) != len(c.labels) {
		panic(fmt.Sprintf("crossregion: %s wants %d label values, got %d", c.name, len(c.labels), len(labelValues)))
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

func (c *CounterVec) metricName() string { return c.name }

func (c *CounterVec) write(w io.Writer) {
	c.mu.Lock()
	keys := make([]string, 0, len(c.values))
	for k := range c.values {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s counter\n", c.name, c.help, c.name)
	for _, k := range keys {
		fmt.Fprintf(w, "%s%s %s\n", c.name, labelString(c.labels, strings.Split(k, "\x00")), formatFloat(c.values[k]))
	}
	c.mu.Unlock()
}

// GaugeFunc is a gauge computed when /metrics is scraped, such as the
// age of a replica. Reading live state at scrape
// time means the gauge can never drift from the truth.
type GaugeFunc struct {
	name, help string
	labels     []string
	read       func() map[string]float64 // joined label values -> value
}

// NewGaugeFunc registers a gauge. read returns values keyed by the label
// values joined with JoinLabelValues.
func (r *Registry) NewGaugeFunc(name, help string, labels []string, read func() map[string]float64) *GaugeFunc {
	g := &GaugeFunc{name: name, help: help, labels: labels, read: read}
	r.register(g)
	return g
}

// JoinLabelValues builds the map key a GaugeFunc's read function returns.
func JoinLabelValues(values ...string) string { return joinLabels(values) }

func (g *GaugeFunc) metricName() string { return g.name }

func (g *GaugeFunc) write(w io.Writer) {
	values := g.read()
	keys := make([]string, 0, len(values))
	for k := range values {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s gauge\n", g.name, g.help, g.name)
	for _, k := range keys {
		fmt.Fprintf(w, "%s%s %s\n", g.name, labelString(g.labels, strings.Split(k, "\x00")), formatFloat(values[k]))
	}
}

// DefaultLatencyBuckets are upper bounds in seconds, from 1 ms to 10 s.
var DefaultLatencyBuckets = []float64{0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10}

// Histogram counts observations into cumulative buckets, like a Prometheus
// histogram.
//
// A histogram cannot give an exact p99 (it only knows which bucket each
// observation fell in), but it is cheap, fixed size, and can be summed
// across many instances, which exact percentiles cannot.
type Histogram struct {
	name, help string
	bounds     []float64
	mu         sync.Mutex
	counts     []uint64 // per bucket, not cumulative; last one is +Inf
	sum        float64
	count      uint64
}

// NewHistogram creates and registers a histogram with the default buckets.
func (r *Registry) NewHistogram(name, help string) *Histogram {
	h := &Histogram{name: name, help: help, bounds: DefaultLatencyBuckets, counts: make([]uint64, len(DefaultLatencyBuckets)+1)}
	r.register(h)
	return h
}

// Observe records one value (seconds for latency).
func (h *Histogram) Observe(v float64) {
	i := sort.SearchFloat64s(h.bounds, v) // first bound >= v
	h.mu.Lock()
	h.counts[i]++
	h.sum += v
	h.count++
	h.mu.Unlock()
}

func (h *Histogram) metricName() string { return h.name }

func (h *Histogram) write(w io.Writer) {
	h.mu.Lock()
	defer h.mu.Unlock()
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s histogram\n", h.name, h.help, h.name)
	var cum uint64
	for i, b := range h.bounds {
		cum += h.counts[i]
		fmt.Fprintf(w, "%s_bucket{le=\"%s\"} %d\n", h.name, formatFloat(b), cum)
	}
	cum += h.counts[len(h.bounds)]
	fmt.Fprintf(w, "%s_bucket{le=\"+Inf\"} %d\n", h.name, cum)
	fmt.Fprintf(w, "%s_sum %s\n%s_count %d\n", h.name, formatFloat(h.sum), h.name, h.count)
}

// Percentile returns the exact p-th percentile (0-100) of samples using the
// nearest-rank method. samples is sorted in place. Load tests use this
// instead of a histogram because they keep every sample anyway.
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
