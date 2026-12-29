// A small metrics module: labelled counters, gauges read at scrape time and
// a latency histogram with p50/p95/p99, written in the Prometheus text
// exposition format for GET /metrics.
//
// Author: Animesh Kumar Dubey

package scheduler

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
// (https://prometheus.io/docs/instrumenting/exposition_formats/). It
// renders into memory first: writing straight to a slow client would hold a
// metric's lock, and every run that updates that metric would wait for it.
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

// CounterVec is a counter with labels, such as runs finished by state.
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
		panic("scheduler: counters only go up")
	}
	if len(labelValues) != len(c.labels) {
		panic(fmt.Sprintf("scheduler: %s wants %d label values, got %d", c.name, len(c.labels), len(labelValues)))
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
// number of queued runs. Reading live state at scrape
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

// LatenessBuckets are upper bounds in seconds for run lateness, from 10 ms
// to an hour: lateness spans far more orders of magnitude than request
// latency (a tick of slack on a quiet day, minutes after a midnight herd).
var LatenessBuckets = []float64{0.01, 0.05, 0.1, 0.25, 0.5, 1, 2, 5, 10, 30, 60, 120, 300, 600, 1800, 3600}

// Metrics are the scheduler's counters and histograms, all in one registry
// so GET /metrics shows them together.
type Metrics struct {
	Registry       *Registry
	JobsCreated    *CounterVec // kind
	Fires          *CounterVec // result: created, duplicate, skipped_overlap, replaced
	FireRejected   *CounterVec // reason: fenced, stale_job, gone
	MisfiredTimes  *CounterVec // policy, action (fired, skipped)
	LeaseEvents    *CounterVec // event: acquired, lost, released
	RunsStarted    *CounterVec // tenant (the first 200, then "other")
	Attempts       *CounterVec // outcome: ok, error, timeout, lease_expired, cancelled
	RunsFinished   *CounterVec // state
	Retries        *CounterVec // (no labels)
	Effects        *CounterVec // result: applied, deduplicated, refused (stale run lease)
	StaleCompletes *CounterVec // (no labels): a worker whose lease had moved on reported back
	Lateness       *Histogram  // first start minus planned time, seconds
	RunDuration    *Histogram  // seconds
	HTTPRequests   *CounterVec // route, code
	HTTPLatency    *Histogram
}

// NewMetrics creates the scheduler metrics in a new registry.
func NewMetrics() *Metrics {
	r := NewRegistry()
	return &Metrics{
		Registry:       r,
		JobsCreated:    r.NewCounterVec("jobs_created_total", "Job definitions created, by kind.", "kind"),
		Fires:          r.NewCounterVec("scheduler_fires_total", "Fire times committed by a scheduler node, by result.", "result"),
		FireRejected:   r.NewCounterVec("scheduler_fire_rejected_total", "Fire commits the database refused, by reason (fenced = stale lease token).", "reason"),
		MisfiredTimes:  r.NewCounterVec("scheduler_misfired_times_total", "Fire times later than the misfire threshold, by policy and what happened to them.", "policy", "action"),
		LeaseEvents:    r.NewCounterVec("scheduler_lease_events_total", "Partition lease events, by event.", "event"),
		RunsStarted:    r.NewCounterVec("runs_started_total", "Runs started for the first time, by tenant (tenants after the first 200 count as other).", "tenant"),
		Attempts:       r.NewCounterVec("run_attempts_total", "Finished attempts, by outcome.", "outcome"),
		RunsFinished:   r.NewCounterVec("runs_finished_total", "Runs that reached a final state, by state.", "state"),
		Retries:        r.NewCounterVec("run_retries_total", "Attempts scheduled again after a failure (with backoff)."),
		Effects:        r.NewCounterVec("effects_total", "Side effects by result: applied, deduplicated by the execution record, or refused (stale run lease).", "result"),
		StaleCompletes: r.NewCounterVec("stale_completions_total", "Completions from a worker whose lease had expired or moved on (ignored)."),
		Lateness:       r.NewHistogram("run_lateness_seconds", "Lateness: first start of a run minus its planned time.", LatenessBuckets),
		RunDuration:    r.NewHistogram("run_duration_seconds", "Duration of finished attempts.", nil),
		HTTPRequests:   r.NewCounterVec("http_requests_total", "HTTP requests by route and status code.", "route", "code"),
		HTTPLatency:    r.NewHistogram("http_request_duration_seconds", "HTTP request latency.", nil),
	}
}
