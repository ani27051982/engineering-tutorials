// The dispatch queue's ordering: which ready run does the next free worker
// get? Two modes:
//
//   - FIFO: one queue in the order runs became ready. One tenant that
//     enqueues 25,000 runs at 13:00 puts every other tenant's runs behind
//     all of them.
//   - WFQ: weighted fair queuing between tenants, as start-time fair
//     queuing. Each tenant has its own queue (ordered by priority, then
//     planned time) and a virtual tag. The next run comes from the tenant
//     with the smallest start tag max(tag, virtual time); serving it adds
//     1/weight to the tenant's tag. A tenant that was idle starts at the
//     current virtual time, so it cannot bank credit, and a tenant with a
//     huge backlog gets its weight's share, no more. A per-tenant cap on
//     running runs (the quota) is applied on top.
//
// Entries are removed lazily: a cancelled run stays in its heap and is
// skipped when it reaches the top.
//
// Author: Animesh Kumar Dubey

package scheduler

import "time"

type tenantQueue struct {
	name   string
	h      *pq[*Run]
	tag    float64
	active bool // in the fairQueue's heap of tenants
}

// tenantLess orders active tenants by start tag. For an active tenant the
// tag is never below the virtual time, so its start tag is its tag.
func tenantLess(a, b *tenantQueue) bool {
	if a.tag != b.tag {
		return a.tag < b.tag
	}
	return a.name < b.name
}

type fairQueue struct {
	mode    string
	weights map[string]float64
	fifo    *pq[*Run]
	tenants map[string]*tenantQueue
	active  *pq[*tenantQueue] // tenants with queued runs, by tag
	vtime   float64
	seq     uint64
	size    int // live entries (queued state)
}

func runLessFIFO(a, b *Run) bool { return a.readySeq < b.readySeq }

func runLessTenant(a, b *Run) bool {
	if a.Priority != b.Priority {
		return a.Priority.Rank() < b.Priority.Rank()
	}
	if !a.PlannedAt.Equal(b.PlannedAt) {
		return a.PlannedAt.Before(b.PlannedAt)
	}
	return a.readySeq < b.readySeq
}

func newFairQueue(mode string, weights map[string]float64) *fairQueue {
	if mode == "" {
		mode = FairWFQ
	}
	return &fairQueue{mode: mode, weights: weights, fifo: newPQ(runLessFIFO), tenants: map[string]*tenantQueue{},
		active: newPQ(tenantLess)}
}

func (q *fairQueue) weight(t string) float64 {
	if w, ok := q.weights[t]; ok && w > 0 {
		return w
	}
	return 1
}

func (q *fairQueue) push(r *Run) {
	q.seq++
	r.readySeq = q.seq
	q.size++
	if q.mode == FairFIFO {
		q.fifo.push(r)
		return
	}
	tq := q.tenants[r.Tenant]
	if tq == nil {
		tq = &tenantQueue{name: r.Tenant, h: newPQ(runLessTenant), tag: q.vtime}
		q.tenants[r.Tenant] = tq
	}
	tq.h.push(r)
	if !tq.active {
		if tq.tag < q.vtime {
			tq.tag = q.vtime // idle tenants do not bank credit
		}
		tq.active = true
		q.active.push(tq)
	}
}

// removed is called when a queued run leaves the queue state without being
// popped (cancelled); its heap entry is skipped later.
func (q *fairQueue) removed() { q.size-- }

// pop returns the next run, or nil. allowed says whether a tenant may start
// another run (its quota).
func (q *fairQueue) pop(allowed func(tenant string) bool) *Run {
	if q.mode == FairFIFO {
		for q.fifo.Len() > 0 {
			r := q.fifo.pop()
			if r.State == RunQueued {
				q.size--
				return r
			}
		}
		return nil
	}
	var held []*tenantQueue
	var best *tenantQueue
	for q.active.Len() > 0 {
		tq := q.active.pop()
		for tq.h.Len() > 0 && tq.h.peek().State != RunQueued {
			tq.h.pop() // lazily drop cancelled entries
		}
		if tq.h.Len() == 0 {
			tq.active = false
			continue
		}
		if allowed != nil && !allowed(tq.name) {
			held = append(held, tq) // over its quota: skip it this time
			continue
		}
		best = tq
		break
	}
	for _, tq := range held {
		q.active.push(tq)
	}
	if best == nil {
		return nil
	}
	r := best.h.pop()
	start := max(best.tag, q.vtime)
	best.tag = start + 1/q.weight(best.name)
	q.vtime = start
	q.size--
	if best.h.Len() > 0 {
		q.active.push(best)
	} else {
		best.active = false
	}
	return r
}

// depth returns the number of queued runs per tenant (for stats).
func (q *fairQueue) depth() map[string]int {
	out := map[string]int{}
	count := func(r *Run) {
		if r.State == RunQueued {
			out[r.Tenant]++
		}
	}
	if q.mode == FairFIFO {
		for _, r := range q.fifo.items {
			count(r)
		}
		return out
	}
	for _, tq := range q.tenants {
		for _, r := range tq.h.items {
			count(r)
		}
	}
	return out
}

// delayedLess orders runs waiting for their due time.
func delayedLess(a, b *Run) bool {
	if !a.DueAt.Equal(b.DueAt) {
		return a.DueAt.Before(b.DueAt)
	}
	return a.seq < b.seq
}

type inflightEntry struct {
	runID string
	token uint64
	at    time.Time
}

func inflightLess(a, b inflightEntry) bool {
	if !a.at.Equal(b.at) {
		return a.at.Before(b.at)
	}
	return a.token < b.token
}
