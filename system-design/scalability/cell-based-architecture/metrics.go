// Metrics in the Prometheus text format, without a library. Routers count
// their requests; everything else is read from the parts when /metrics is
// scraped, so it cannot drift from the truth.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"bytes"
	"errors"
	"fmt"
	"io"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// samples maps a label part such as `cell="cell-1"` to a value.
type samples map[string]float64

// label writes one label part. Values come from the program and the map,
// never from a request, so their number is bounded.
func label(pairs ...string) string {
	var parts []string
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
		at := ""
		if k != "" {
			at = "{" + k + "}"
		}
		fmt.Fprintf(w, "%s%s %s\n", name, at, strconv.FormatFloat(s[k], 'g', -1, 64))
	}
}

// latencyBounds are the histogram's upper bounds in seconds.
var latencyBounds = []float64{0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5}

// requestStats counts what a router does.
type requestStats struct {
	mu        sync.Mutex
	counts    samples
	buckets   []float64 // cumulative, the last one is +Inf
	seconds   float64
	redirects float64
	refreshes samples
}

func newRequestStats() *requestStats {
	return &requestStats{counts: samples{}, buckets: make([]float64, len(latencyBounds)+1), refreshes: samples{}}
}

func (r *requestStats) add(cell string, status int, reason string, took time.Duration) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.counts[label("cell", cell, "status", strconv.Itoa(status), "reason", reason)]++
	r.seconds += took.Seconds()
	for i := range r.buckets {
		if i == len(latencyBounds) || took.Seconds() <= latencyBounds[i] {
			r.buckets[i]++
		}
	}
}

func (r *requestStats) moved() {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.redirects++
}

func (r *requestStats) refresh(err error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	result := "ok"
	switch {
	case errors.Is(err, errNotSaved):
		result = "not saved"
	case err != nil:
		result = "failed"
	}
	r.refreshes[label("result", result)]++
}

// Redirects returns how often a cell has told this router that a customer
// had moved.
func (r *Router) Redirects() int {
	r.stats.mu.Lock()
	defer r.stats.mu.Unlock()
	return int(r.stats.redirects)
}

// WriteMetrics writes what this router knows. The text is finished before the
// first byte leaves: a reader that does not read must not hold the lock that
// every request needs.
func (r *Router) WriteMetrics(out io.Writer) {
	var text bytes.Buffer
	r.metrics(&text)
	_, _ = out.Write(text.Bytes()) // the reader is gone; there is nobody to tell
}

func (r *Router) metrics(w io.Writer) {
	open := samples{}
	for cell, is := range r.openBreakers() {
		open[label("cell", cell)] = 0
		if is {
			open[label("cell", cell)] = 1
		}
	}
	m := r.Maps.Status()
	s := r.stats
	s.mu.Lock()
	defer s.mu.Unlock()
	writeMetric(w, "router_requests_total", "counter", "Requests by cell, status and reason.", s.counts)
	const name = "router_request_seconds"
	fmt.Fprintf(w, "# HELP %s Time of a request, the cell included.\n# TYPE %s histogram\n", name, name)
	for i, n := range s.buckets {
		le := "+Inf"
		if i < len(latencyBounds) {
			le = strconv.FormatFloat(latencyBounds[i], 'g', -1, 64)
		}
		fmt.Fprintf(w, "%s_bucket{le=%q} %g\n", name, le, n)
	}
	fmt.Fprintf(w, "%s_sum %g\n%s_count %g\n", name, s.seconds, name, s.buckets[len(latencyBounds)])
	writeMetric(w, "router_redirects_total", "counter", "Calls that found their customer moved.", samples{"": s.redirects})
	writeMetric(w, "router_held_requests", "gauge", "Requests waiting for a customer that is being switched.", samples{"": float64(r.held.Load())})
	writeMetric(w, "router_breaker_open", "gauge", "1 while the router does not ask the cell.", open)
	writeMetric(w, "router_map_version", "gauge", "Version of the map in use.", samples{"": float64(m.Version)})
	writeMetric(w, "router_map_refused_total", "counter", "Maps that were refused as damaged, empty, old or incomplete.", samples{"": float64(m.Refused)})
	writeMetric(w, "router_map_refreshes_total", "counter", "Times the map store was asked, by result; not saved: the new map is in use, and its copy on disk is old.", s.refreshes)
}
