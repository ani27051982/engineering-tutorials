// A small metrics module: labelled counters, gauges read at scrape time,
// latency histograms (one or one per label value, such as per API route)
// with p50/p95/p99, written in the Prometheus text exposition format for
// GET /metrics.
//
// Author: Animesh Kumar Dubey

package delivery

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
// (https://prometheus.io/docs/instrumenting/exposition_formats/). The text is
// built in memory first: the metrics are locked while they are read, and a
// scraper that reads slowly must not hold up the requests that count on them.
func (r *Registry) WritePrometheus(out io.Writer) {
	w := &bytes.Buffer{}
	r.mu.Lock()
	items := append([]collector(nil), r.items...)
	r.mu.Unlock()
	sort.SliceStable(items, func(i, j int) bool { return items[i].metricName() < items[j].metricName() })
	for _, c := range items {
		c.write(w)
	}
	_, _ = out.Write(w.Bytes())
}

// String returns the whole exposition, handy in tests and logs.
func (r *Registry) String() string {
	var sb strings.Builder
	r.WritePrometheus(&sb)
	return sb.String()
}

// CounterVec is a counter with labels, such as requests shed by class and reason.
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
		panic("delivery: counters only go up")
	}
	if len(labelValues) != len(c.labels) {
		panic(fmt.Sprintf("delivery: %s wants %d label values, got %d", c.name, len(c.labels), len(labelValues)))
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
// number of orders in flight. Reading live state at scrape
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
// histogram, and estimates quantiles from them.
//
// A histogram cannot give an exact p99 (it only knows which bucket each
// observation fell in), but it is cheap, fixed size, and can be summed
// across many instances, which exact percentiles cannot. Quantile uses the
// same linear interpolation as PromQL's histogram_quantile.
type Histogram struct {
	name, help string
	bounds     []float64
	mu         sync.Mutex
	counts     []uint64 // per bucket, not cumulative; last one is +Inf
	sum        float64
	count      uint64
}

// NewHistogram creates and registers a histogram; nil buckets means
// DefaultLatencyBuckets.
func (r *Registry) NewHistogram(name, help string, buckets []float64) *Histogram {
	h := NewHistogram(name, help, buckets)
	r.register(h)
	return h
}

// NewHistogram creates a histogram that is not registered anywhere.
func NewHistogram(name, help string, buckets []float64) *Histogram {
	if buckets == nil {
		buckets = DefaultLatencyBuckets
	}
	b := append([]float64(nil), buckets...)
	sort.Float64s(b)
	return &Histogram{name: name, help: help, bounds: b, counts: make([]uint64, len(b)+1)}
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

// Count returns the number of observations.
func (h *Histogram) Count() uint64 {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.count
}

// Quantile estimates the q-quantile (0 < q < 1), for example 0.99 for p99.
// It returns 0 with no observations and the largest finite bound when the
// quantile falls in the +Inf bucket, as histogram_quantile does.
func (h *Histogram) Quantile(q float64) float64 {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.count == 0 {
		return 0
	}
	rank := q * float64(h.count)
	var cum uint64
	for i, c := range h.counts {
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

// HistogramVec is one histogram per label value, such as request latency per
// API route. Each child is written with its label and the le bucket label.
type HistogramVec struct {
	name, help string
	label      string
	bounds     []float64
	mu         sync.Mutex
	children   map[string]*Histogram
}

// NewHistogramVec creates and registers a histogram family with one label.
func (r *Registry) NewHistogramVec(name, help, label string, buckets []float64) *HistogramVec {
	if buckets == nil {
		buckets = DefaultLatencyBuckets
	}
	h := &HistogramVec{name: name, help: help, label: label, bounds: buckets, children: map[string]*Histogram{}}
	r.register(h)
	return h
}

// With returns the child histogram for a label value, creating it on first use.
func (h *HistogramVec) With(value string) *Histogram {
	h.mu.Lock()
	defer h.mu.Unlock()
	c, ok := h.children[value]
	if !ok {
		c = NewHistogram(h.name, h.help, h.bounds)
		h.children[value] = c
	}
	return c
}

// Labels returns the label values seen so far, sorted.
func (h *HistogramVec) Labels() []string {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := make([]string, 0, len(h.children))
	for k := range h.children {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

func (h *HistogramVec) metricName() string { return h.name }

func (h *HistogramVec) write(w io.Writer) {
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s histogram\n", h.name, h.help, h.name)
	lbl := h.label + `="`
	for _, v := range h.Labels() {
		c := h.With(v)
		c.mu.Lock()
		var cum uint64
		ev := escapeLabel(v)
		for i, b := range c.bounds {
			cum += c.counts[i]
			fmt.Fprintf(w, "%s_bucket{%s%s\",le=\"%s\"} %d\n", h.name, lbl, ev, formatFloat(b), cum)
		}
		cum += c.counts[len(c.bounds)]
		fmt.Fprintf(w, "%s_bucket{%s%s\",le=\"+Inf\"} %d\n", h.name, lbl, ev, cum)
		fmt.Fprintf(w, "%s_sum{%s%s\"} %s\n%s_count{%s%s\"} %d\n", h.name, lbl, ev, formatFloat(c.sum), h.name, lbl, ev, c.count)
		c.mu.Unlock()
	}
}
