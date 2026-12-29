// A small metrics module: labelled counters, gauges read at scrape time and
// a latency histogram with p50/p95/p99, written in the Prometheus text
// exposition format for GET /metrics.
//
// Author: Animesh Kumar Dubey

package lb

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
// (https://prometheus.io/docs/instrumenting/exposition_formats/).
//
// The text is built in memory first. Writing to w while a counter's lock is
// held would let one client that asks for /metrics and does not read the
// answer block every request that wants to count itself.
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

// String returns the whole exposition, handy in tests and logs.
func (r *Registry) String() string {
	var sb strings.Builder
	r.WritePrometheus(&sb)
	return sb.String()
}

// CounterVec is a counter with labels, such as requests by backend and code.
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
		panic("lb: counters only go up")
	}
	if len(labelValues) != len(c.labels) {
		panic(fmt.Sprintf("lb: %s wants %d label values, got %d", c.name, len(c.labels), len(labelValues)))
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

// Forget drops every series whose first label has the given value, such as
// all counters of a backend that has left the pool.
func (c *CounterVec) Forget(first string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for k := range c.values {
		if v, _, _ := strings.Cut(k, "\x00"); v == first {
			delete(c.values, k)
		}
	}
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
// number of in-flight requests per backend. Reading live state at scrape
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
// across many proxies, which exact percentiles cannot. Quantile uses the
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

// ProxyMetrics are the metrics a Proxy records. Build them with
// NewProxyMetrics and pass them in ProxyConfig.Metrics.
type ProxyMetrics struct {
	Registry *Registry
	// Requests counts upstream attempts by backend and status code. A
	// transport error is recorded as code 502 and a per-try timeout as 504,
	// the codes the client would see.
	Requests *CounterVec
	// Ejections counts outlier and passive-health ejections by backend and
	// reason (consecutive_5xx, success_rate, failure_percentage, passive).
	Ejections *CounterVec
	// Retries counts retry decisions: outcome="retried" or "budget_exhausted".
	Retries *CounterVec
	// Duration is the end-to-end latency the client saw, retries included.
	Duration *Histogram
	// Responses counts what clients received, by code.
	Responses *CounterVec

	gaugesOnce sync.Once
}

// NewProxyMetrics creates the proxy's metrics in a new registry. NewProxy
// adds two gauges read at scrape time: in-flight requests per backend and
// whether each backend may receive new requests.
func NewProxyMetrics() *ProxyMetrics {
	r := NewRegistry()
	return &ProxyMetrics{
		Registry:  r,
		Requests:  r.NewCounterVec("lb_upstream_requests_total", "Upstream attempts by backend and status code.", "backend", "code"),
		Ejections: r.NewCounterVec("lb_ejections_total", "Backend ejections by reason.", "backend", "reason"),
		Retries:   r.NewCounterVec("lb_retries_total", "Retry decisions by outcome.", "outcome"),
		Duration:  r.NewHistogram("lb_request_duration_seconds", "Client-visible request latency, retries included.", nil),
		Responses: r.NewCounterVec("lb_responses_total", "Responses sent to clients by status code.", "code"),
	}
}

// registerBackendGauges is called once by NewProxy.
func (m *ProxyMetrics) registerBackendGauges(backends func() []*Backend, up func(*Backend) bool) {
	m.gaugesOnce.Do(func() {
		m.Registry.NewGaugeFunc("lb_backend_active_requests", "In-flight requests per backend.", []string{"backend"}, func() map[string]float64 {
			out := map[string]float64{}
			for _, b := range backends() {
				out[JoinLabelValues(b.Name)] = float64(b.Active())
			}
			return out
		})
		m.Registry.NewGaugeFunc("lb_backend_up", "1 if the backend may receive new requests.", []string{"backend"}, func() map[string]float64 {
			out := map[string]float64{}
			for _, b := range backends() {
				v := 0.0
				if up(b) {
					v = 1
				}
				out[JoinLabelValues(b.Name)] = v
			}
			return out
		})
	})
}
