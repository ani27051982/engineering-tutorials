// The health of a cell: requests and errors in slots of ten seconds, with a
// line per customer. The release controller compares cells with it. A rate
// over everybody hides a release that breaks a few customers completely, so
// customers are counted as well.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"sync"
	"time"
)

const (
	healthSlot = 10 * time.Second
	healthKeep = time.Hour
)

type tally struct{ requests, errors int }

type slot struct {
	start time.Time
	by    map[string]*tally
}

// HealthLog counts requests by time and customer. It is safe for concurrent
// use.
type HealthLog struct {
	mu    sync.Mutex
	slots []slot
}

// Add counts requests of a customer at time now, some of which failed.
func (h *HealthLog) Add(now time.Time, customer string, requests, errors int) {
	h.mu.Lock()
	defer h.mu.Unlock()
	start := now.Truncate(healthSlot)
	if n := len(h.slots); n == 0 || h.slots[n-1].start.Before(start) {
		h.slots = append(h.slots, slot{start, map[string]*tally{}})
		for now.Sub(h.slots[0].start) > healthKeep {
			h.slots = h.slots[1:]
		}
	}
	by := h.slots[len(h.slots)-1].by
	if by[customer] == nil {
		by[customer] = &tally{}
	}
	by[customer].requests += requests
	by[customer].errors += errors
}

// Health is what a cell reports about a stretch of time.
type Health struct {
	Version   string `json:"version"`
	Requests  int    `json:"requests"`
	Errors    int    `json:"errors"`    // answers that are the cell's fault (5xx)
	Customers int    `json:"customers"` // with at least one request
	Failing   int    `json:"failing"`   // customers for whom most requests failed
}

// minSample is how many requests of one customer it takes to judge.
const minSample = 5

// Since sums up everything from the slot of time at on.
func (h *HealthLog) Since(at time.Time) Health {
	h.mu.Lock()
	defer h.mu.Unlock()
	sum := map[string]tally{}
	for _, s := range h.slots {
		if s.start.Before(at.Truncate(healthSlot)) {
			continue
		}
		for c, t := range s.by {
			sum[c] = tally{sum[c].requests + t.requests, sum[c].errors + t.errors}
		}
	}
	out := Health{Customers: len(sum)}
	for _, t := range sum {
		out.Requests += t.requests
		out.Errors += t.errors
		if t.requests >= minSample && 2*t.errors > t.requests {
			out.Failing++
		}
	}
	return out
}

// add merges the health of several cells.
func (h Health) add(o Health) Health {
	return Health{h.Version, h.Requests + o.Requests, h.Errors + o.Errors, h.Customers + o.Customers, h.Failing + o.Failing}
}

func share(part, whole int) float64 { return float64(part) / float64(max(whole, 1)) }
