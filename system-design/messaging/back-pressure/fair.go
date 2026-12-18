// Fairness between tenants that share one pipeline.
//
// With one shared FIFO buffer, back-pressure is blind: when a noisy tenant
// fills the buffer, every tenant's messages wait behind it or are dropped
// with it. FairQueue gives each tenant its own bounded queue and serves
// them by deficit round robin (DRR, Shreedhar and Varghese 1995), an O(1)
// approximation of weighted fair queueing: each round, every tenant with
// messages gets weight x quantum credit and is served while it has credit.
// A tenant that sends more than its share only fills (and overflows) its
// own queue; the others keep their share of the sink and their latency.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"sort"
	"sync"
)

// FairQueue is a set of per-tenant FIFO queues served by deficit round
// robin. Safe for concurrent use.
type FairQueue[T any] struct {
	mu        sync.Mutex
	perTenant int
	quantum   float64
	weights   map[string]float64
	queues    map[string]*deque[T]
	deficit   map[string]float64
	active    []string // tenants with messages, in round-robin order
	pos       int
	served    map[string]uint64
	dropped   map[string]uint64
	size      int
	peak      int
}

// NewFairQueue gives each tenant a queue of perTenant messages. Tenants
// not in weights get weight 1.
func NewFairQueue[T any](perTenant int, weights map[string]float64) *FairQueue[T] {
	w := map[string]float64{}
	for k, v := range weights {
		w[k] = v
	}
	return &FairQueue[T]{perTenant: perTenant, quantum: 1, weights: w, queues: map[string]*deque[T]{},
		deficit: map[string]float64{}, served: map[string]uint64{}, dropped: map[string]uint64{}}
}

func (f *FairQueue[T]) weight(t string) float64 {
	if w, ok := f.weights[t]; ok && w > 0 {
		return w
	}
	return 1
}

// Offer adds item to tenant's queue, or drops it if that queue is full.
func (f *FairQueue[T]) Offer(tenant string, item T) OfferResult {
	f.mu.Lock()
	defer f.mu.Unlock()
	q := f.queues[tenant]
	if q == nil {
		q = &deque[T]{}
		f.queues[tenant] = q
	}
	if q.len() >= f.perTenant {
		f.dropped[tenant]++
		return DroppedNewest
	}
	if q.len() == 0 {
		f.active = append(f.active, tenant)
	}
	q.pushBack(item)
	f.size++
	if f.size > f.peak {
		f.peak = f.size
	}
	return Accepted
}

// Poll returns the next item in DRR order and its tenant.
func (f *FairQueue[T]) Poll() (T, string, bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	var zero T
	for len(f.active) > 0 {
		if f.pos >= len(f.active) {
			f.pos = 0
		}
		t := f.active[f.pos]
		q := f.queues[t]
		if f.deficit[t] < 1 {
			// A new round for this tenant: add its quantum and move on if
			// that is still not enough for one message (weights below 1).
			f.deficit[t] += f.quantum * f.weight(t)
			if f.deficit[t] < 1 {
				f.pos++
				continue
			}
		}
		item := q.popFront()
		f.deficit[t]--
		f.size--
		f.served[t]++
		if q.len() == 0 {
			// An idle tenant keeps no credit (DRR resets the deficit), so
			// it cannot save up a burst while it is quiet.
			f.deficit[t] = 0
			f.active = append(f.active[:f.pos], f.active[f.pos+1:]...)
		} else if f.deficit[t] < 1 {
			f.pos++
		}
		return item, t, true
	}
	return zero, "", false
}

// Len is the number of queued items over all tenants.
func (f *FairQueue[T]) Len() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.size
}

// LenOf is the number queued for one tenant.
func (f *FairQueue[T]) LenOf(tenant string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	if q := f.queues[tenant]; q != nil {
		return q.len()
	}
	return 0
}

// Peak is the most items ever queued at once.
func (f *FairQueue[T]) Peak() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.peak
}

// TenantStats is what one tenant got.
type TenantStats struct {
	Tenant  string `json:"tenant"`
	Depth   int    `json:"depth"`
	Served  uint64 `json:"served"`
	Dropped uint64 `json:"dropped"`
}

// Stats returns per-tenant totals sorted by tenant.
func (f *FairQueue[T]) Stats() []TenantStats {
	f.mu.Lock()
	defer f.mu.Unlock()
	names := make([]string, 0, len(f.queues))
	for t := range f.queues {
		names = append(names, t)
	}
	sort.Strings(names)
	out := make([]TenantStats, 0, len(names))
	for _, t := range names {
		out = append(out, TenantStats{Tenant: t, Depth: f.queues[t].len(), Served: f.served[t], Dropped: f.dropped[t]})
	}
	return out
}
