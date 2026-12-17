// A small metrics module: labelled counters, gauges read at scrape time and
// a latency histogram with p50/p95/p99, written in the Prometheus text
// exposition format for GET /metrics.
//
// Author: Animesh Kumar Dubey

package election

import (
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
func (r *Registry) WritePrometheus(w io.Writer) {
	r.mu.Lock()
	items := append([]collector(nil), r.items...)
	r.mu.Unlock()
	sort.SliceStable(items, func(i, j int) bool { return items[i].metricName() < items[j].metricName() })
	for _, c := range items {
		c.write(w)
	}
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
		panic("election: counters only go up")
	}
	if len(labelValues) != len(c.labels) {
		panic(fmt.Sprintf("election: %s wants %d label values, got %d", c.name, len(c.labels), len(labelValues)))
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
// term or commit index of a node. Reading live state at scrape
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
// across many nodes, which exact percentiles cannot. Quantile uses the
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

// CounterFunc is a counter whose value is read at scrape time from state
// kept elsewhere (here: a Raft node's own counters).
type CounterFunc struct {
	name, help string
	read       func() float64
}

// NewCounterFunc registers a counter read by read.
func (r *Registry) NewCounterFunc(name, help string, read func() float64) *CounterFunc {
	c := &CounterFunc{name: name, help: help, read: read}
	r.register(c)
	return c
}

func (c *CounterFunc) metricName() string { return c.name }

func (c *CounterFunc) write(w io.Writer) {
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s counter\n%s %s\n", c.name, c.help, c.name, c.name, formatFloat(c.read()))
}

// scaledHistogram exposes a histogram kept in one unit (ticks) in another
// (seconds), converting bounds and sum at scrape time.
type scaledHistogram struct {
	name, help string
	h          *Histogram
	scale      func() float64
}

func (s *scaledHistogram) metricName() string { return s.name }

func (s *scaledHistogram) write(w io.Writer) {
	k := s.scale()
	s.h.mu.Lock()
	defer s.h.mu.Unlock()
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s histogram\n", s.name, s.help, s.name)
	var cum uint64
	for i, b := range s.h.bounds {
		cum += s.h.counts[i]
		fmt.Fprintf(w, "%s_bucket{le=\"%s\"} %d\n", s.name, formatFloat(math.Round(b*k*1e9)/1e9), cum)
	}
	cum += s.h.counts[len(s.h.bounds)]
	fmt.Fprintf(w, "%s_bucket{le=\"+Inf\"} %d\n", s.name, cum)
	fmt.Fprintf(w, "%s_sum %s\n%s_count %d\n", s.name, formatFloat(math.Round(s.h.sum*k*1e9)/1e9), s.name, s.h.count)
}

// NodeCounters are one node's counters, as /metrics reports them.
type NodeCounters struct {
	ElectionsStarted int `json:"elections_started"`
	PreVotesStarted  int `json:"prevotes_started"`
	BecameLeader     int `json:"became_leader"`
	LeaderChanges    int `json:"leader_changes_seen"`
	SnapshotsTaken   int `json:"snapshots_taken"`
	SnapshotsSent    int `json:"snapshots_sent"`
	EntriesTruncated int `json:"entries_truncated"`
}

// Counters returns node id's counters.
func (c *Cluster) Counters(id int) NodeCounters {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	if !ok {
		return NodeCounters{}
	}
	s := n.stats
	return NodeCounters{s.electionsStarted, s.preVotesStarted, s.becameLeader, s.leaderChanges,
		s.snapshotsTaken, s.snapshotsSent, s.entriesTruncated}
}

// CommitLatencyTicks returns node id's commit latency (Propose to applied,
// as leader) at quantile q, in ticks.
func (c *Cluster) CommitLatencyTicks(id int, q float64) float64 {
	c.mu.Lock()
	n, ok := c.nodes[id]
	c.mu.Unlock()
	if !ok {
		return 0
	}
	return n.stats.commitLatency.Quantile(q)
}

// NewRaftMetrics builds the registry behind a Raft node's GET /metrics:
// gauges read from the node's status at scrape time, counters kept by the
// node, and its append round-trip and commit latency histograms in
// seconds.
func NewRaftMetrics(c *Cluster, id int) *Registry {
	r := NewRegistry()
	status := func() NodeStatus { return c.Status(id) }
	gauge := func(name, help string, f func(NodeStatus) int) {
		r.NewGaugeFunc(name, help, nil, func() map[string]float64 {
			return map[string]float64{JoinLabelValues(): float64(f(status()))}
		})
	}
	gauge("raft_term", "Current term of this node.", func(s NodeStatus) int { return s.Term })
	gauge("raft_leader_id", "Node this node believes leads (0 = unknown).", func(s NodeStatus) int { return s.Leader })
	gauge("raft_commit_index", "Highest log index known to be committed.", func(s NodeStatus) int { return s.CommitIndex })
	gauge("raft_applied_index", "Highest log index applied to the state machine.", func(s NodeStatus) int { return s.LastApplied })
	gauge("raft_last_log_index", "Index of the last entry in the log.", func(s NodeStatus) int { return s.LastLogIndex })
	gauge("raft_snapshot_index", "Log index covered by the latest snapshot.", func(s NodeStatus) int { return s.SnapshotIndex })
	gauge("raft_up", "1 if the node is running.", func(s NodeStatus) int {
		if s.Up {
			return 1
		}
		return 0
	})
	r.NewGaugeFunc("raft_role", "1 for the node's current role.", []string{"role"}, func() map[string]float64 {
		cur := status().Role
		out := map[string]float64{}
		for _, role := range []Role{Follower, Candidate, Leader, PreCandidate} {
			v := 0.0
			if role.String() == cur {
				v = 1
			}
			out[JoinLabelValues(role.String())] = v
		}
		return out
	})
	counter := func(name, help string, f func(NodeCounters) int) {
		r.NewCounterFunc(name, help, func() float64 { return float64(f(c.Counters(id))) })
	}
	counter("raft_elections_started_total", "Elections this node started (terms it raised).", func(s NodeCounters) int { return s.ElectionsStarted })
	counter("raft_prevotes_started_total", "Pre-vote rounds this node started.", func(s NodeCounters) int { return s.PreVotesStarted })
	counter("raft_became_leader_total", "Times this node won an election.", func(s NodeCounters) int { return s.BecameLeader })
	counter("raft_leader_changes_seen_total", "Times the leader this node follows changed.", func(s NodeCounters) int { return s.LeaderChanges })
	counter("raft_snapshots_taken_total", "Snapshots taken (log compactions).", func(s NodeCounters) int { return s.SnapshotsTaken })
	counter("raft_snapshots_sent_total", "Snapshots sent to lagging followers.", func(s NodeCounters) int { return s.SnapshotsSent })
	counter("raft_entries_truncated_total", "Uncommitted entries dropped during log repair.", func(s NodeCounters) int { return s.EntriesTruncated })
	c.mu.Lock()
	n := c.nodes[id]
	c.mu.Unlock()
	if n != nil {
		seconds := func() float64 { return c.TickDuration().Seconds() }
		r.register(&scaledHistogram{"raft_append_rtt_seconds", "Leader: AppendEntries round trip.", n.stats.appendRTT, seconds})
		r.register(&scaledHistogram{"raft_commit_latency_seconds", "Leader: time from Propose to applied.", n.stats.commitLatency, seconds})
	}
	return r
}
