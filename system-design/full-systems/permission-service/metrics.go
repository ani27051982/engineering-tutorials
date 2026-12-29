// Metrics in the Prometheus text format, without a library. Most values are
// read from the parts of the service when /metrics is scraped, so they can
// not drift from the truth; only requests are counted here.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"bytes"
	"fmt"
	"io"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// samples maps a label part such as `region="eu-west"` to a value.
type samples map[string]float64

// label writes one label part. Names and values come from the program and
// from the configuration, never from a request.
func label(pairs ...string) string {
	parts := make([]string, 0, len(pairs)/2)
	for i := 0; i+1 < len(pairs); i += 2 {
		parts = append(parts, pairs[i]+"="+strconv.Quote(pairs[i+1]))
	}
	return strings.Join(parts, ",")
}

func writeMetric(w io.Writer, name, kind, help string, s samples) {
	fmt.Fprintf(w, "# HELP %s %s\n# TYPE %s %s\n", name, help, name, kind)
	keys := make([]string, 0, len(s))
	for k := range s {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		labels := ""
		if k != "" {
			labels = "{" + k + "}"
		}
		fmt.Fprintf(w, "%s%s %s\n", name, labels, strconv.FormatFloat(s[k], 'g', -1, 64))
	}
}

// latencyBounds are the histogram's upper bounds in seconds.
var latencyBounds = []float64{0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5}

// requestStats counts the gateway's requests and their time.
type requestStats struct {
	mu      sync.Mutex
	counts  samples
	buckets []float64 // cumulative, the last one is +Inf
	seconds float64
}

func newRequestStats() *requestStats {
	return &requestStats{counts: samples{}, buckets: make([]float64, len(latencyBounds)+1)}
}

func (r *requestStats) add(route string, status int, took time.Duration) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.counts[label("route", route, "status", strconv.Itoa(status))]++
	r.seconds += took.Seconds()
	for i := range r.buckets {
		if i == len(latencyBounds) || took.Seconds() <= latencyBounds[i] {
			r.buckets[i]++
		}
	}
}

func (r *requestStats) write(w io.Writer) {
	r.mu.Lock()
	defer r.mu.Unlock()
	writeMetric(w, "gateway_requests_total", "counter", "Requests by route and status.", r.counts)
	const name = "gateway_request_seconds"
	fmt.Fprintf(w, "# HELP %s Time spent on a request, the hop included.\n# TYPE %s histogram\n", name, name)
	for i, n := range r.buckets {
		le := "+Inf"
		if i < len(latencyBounds) {
			le = strconv.FormatFloat(latencyBounds[i], 'g', -1, 64)
		}
		fmt.Fprintf(w, "%s_bucket{le=%q} %g\n", name, le, n)
	}
	fmt.Fprintf(w, "%s_sum %g\n%s_count %g\n", name, r.seconds, name, r.buckets[len(latencyBounds)])
}

// WriteMetrics writes everything the cluster can tell about itself. The text
// is complete before the first byte goes to w: w may be a client that does
// not read, and the counters' lock is one that every request needs.
func (c *Cluster) WriteMetrics(w io.Writer) {
	var b bytes.Buffer
	c.metrics(&b)
	_, _ = w.Write(b.Bytes()) // the client is gone; there is nobody to tell
}

func (c *Cluster) metrics(w io.Writer) {
	c.gateway.stats.write(w)
	writeMetric(w, "gateway_failovers_total", "counter", "Calls that went to the next check server on the ring.",
		samples{"": float64(c.gateway.failovers.Load())})

	decisions := samples{}
	for k, n := range c.Log.Counts() {
		decisions[label("answer", k[0], "from", k[1])] = float64(n)
	}
	writeMetric(w, "permission_decisions_total", "counter", "Checks by answer, and by source or reason for refusing.", decisions)

	reads, breakers, opened := samples{}, samples{}, samples{}
	answers, hedges := samples{}, samples{}
	lag, version, indexed, index := samples{}, samples{}, samples{}, samples{}
	now := c.clock.Now()
	for _, r := range c.Regions {
		at := label("region", r.Name)
		if p, err := r.Position(); err == nil {
			lag[at], version[at] = now.Sub(p.AsOf).Seconds(), float64(p.Version)
		}
		st := r.Index.Stats()
		index[label("region", r.Name, "kind", "member-to-group")] = float64(st.Direct)
		index[label("region", r.Name, "kind", "group-to-group")] = float64(st.Nested)
		indexed[at] = float64(st.Applied)
		for _, s := range c.serversOf(r.Name) {
			t := s.Shared.Stats()
			for how, n := range map[string]int64{"store": t.Reads, "waited": t.Joined, "kept": t.Hits, "whole-set": t.Hot} {
				reads[label("region", r.Name, "how", how)] += float64(n)
			}
			answers[label("server", s.Name)] = float64(s.Cache.Len())
			for to, b := range map[string]*Breaker{"replicas": s.Store.Local, "main": s.Store.Main} {
				breakers[label("server", s.Name, "to", to)] = float64(b.State())
				opened[label("region", r.Name, "to", to)] += float64(b.Opened())
			}
			if s.Store.Hedge != nil {
				hedges[at] += float64(s.Store.Hedge.Sent())
			}
		}
	}
	writeMetric(w, "permission_tuple_reads_total", "counter", "Tuple queries: sent to the store, waited for somebody else's read, or kept.", reads)
	writeMetric(w, "permission_hedged_reads_total", "counter", "Second read requests sent because the first was slow.", hedges)
	writeMetric(w, "permission_breaker_state", "gauge", "0 closed, 1 half-open, 2 open.", breakers)
	writeMetric(w, "permission_breaker_opened_total", "counter", "Times a breaker opened.", opened)
	writeMetric(w, "permission_cached_questions", "gauge", "Questions in the answer cache.", answers)
	writeMetric(w, "permission_replica_age_seconds", "gauge", "How old the region's newest known state is.", lag)
	writeMetric(w, "permission_version", "gauge", "Newest version that a replica of the region has applied.", version)
	writeMetric(w, "permission_index_version", "gauge", "Newest version that the region's group index has.", indexed)
	writeMetric(w, "permission_index_entries", "gauge", "Entries of the group index.", index)
	writeMetric(w, "permission_log_records", "gauge", "Commits still in the change log.", samples{"": float64(c.Main.LogLen())})
	writeMetric(w, "permission_tuple_ranges", "gauge", "Version ranges stored in the main region.", samples{"": float64(c.Main.tuples.Ranges())})
}
