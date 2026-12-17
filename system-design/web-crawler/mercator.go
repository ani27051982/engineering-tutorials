// Mercator-style frontier: front queues by priority, back queues per host
// for politeness, and a heap of hosts ordered by when each may next be
// contacted.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"container/heap"
	"time"
)

// MercatorConfig sizes a MercatorFrontier; zero values take the defaults.
type MercatorConfig struct {
	// Priorities is the number of front queues; 0 is the most urgent.
	// Default 3.
	Priorities int
	// Weights is how many URLs each front queue gives per round when all
	// have work (smooth weighted round robin, so a low priority is slowed
	// but never starved). Default 2^(Priorities-1-i): 4, 2, 1.
	Weights []int
	// BackQueues is the most hosts that hold a back queue at once. Mercator
	// keeps it at about three times the number of fetch threads: enough
	// hosts to keep every thread busy while each host waits its delay, few
	// enough that priority still decides what is fetched. Default 64.
	BackQueues int
}

// MercatorFrontier is the frontier of the Mercator crawler (Heydon and
// Najork, 1999) as the crawler chapter of Introduction to Information
// Retrieval describes it:
//
//   - Push puts a URL in a front queue chosen by its priority (for example
//     how important the page is, or how overdue its recrawl is);
//   - a router moves URLs from the front queues into back queues, one per
//     host, while fewer than BackQueues hosts have one; a URL for a host
//     that already has a back queue joins it;
//   - Pop takes the host at the top of a min-heap ordered by the time the
//     host may next be contacted, if that time has come.
//
// Front queues decide what matters, back queues decide what is polite.
// The host's next-allowed time outlives its back queue (Done can empty and
// free it), so a host whose queue was freed and refilled still waits its
// delay (TestRegression_EmptiedBackQueueForgotTheHostsDelay).
//
// It is not safe for concurrent use: a crawler node owns one and drives it
// from its coordinator.
type MercatorFrontier struct {
	cfg     MercatorConfig
	front   [][]Item
	current []int // smooth weighted round robin state
	back    map[string]*backQueue
	ready   hostHeap
	nextFor map[string]time.Time // host -> next allowed, kept after its back queue is freed
	size    int
	seq     int
}

type backQueue struct {
	host        string
	items       []Item
	nextAllowed time.Time
	busy        bool
	index       int // position in the heap, -1 when not in it
	seq         int // creation order, for deterministic ties
}

// NewMercatorFrontier returns an empty frontier.
func NewMercatorFrontier(cfg MercatorConfig) *MercatorFrontier {
	if cfg.Priorities <= 0 {
		cfg.Priorities = 3
	}
	if len(cfg.Weights) != cfg.Priorities {
		cfg.Weights = make([]int, cfg.Priorities)
		for i := range cfg.Weights {
			cfg.Weights[i] = 1 << (cfg.Priorities - 1 - i)
		}
	}
	if cfg.BackQueues <= 0 {
		cfg.BackQueues = 64
	}
	return &MercatorFrontier{cfg: cfg, front: make([][]Item, cfg.Priorities), current: make([]int, cfg.Priorities),
		back: map[string]*backQueue{}, nextFor: map[string]time.Time{}}
}

// Push adds it to the front queue of its Priority (clamped to the range).
func (f *MercatorFrontier) Push(it Item) {
	p := it.Priority
	if p < 0 {
		p = 0
	}
	if p >= len(f.front) {
		p = len(f.front) - 1
	}
	it.Priority = p
	f.front[p] = append(f.front[p], it)
	f.size++
}

// pullFront takes the next URL from the front queues by smooth weighted
// round robin over the non-empty ones (the nginx algorithm).
func (f *MercatorFrontier) pullFront() (Item, bool) {
	best, total := -1, 0
	for i, q := range f.front {
		if len(q) == 0 {
			continue
		}
		f.current[i] += f.cfg.Weights[i]
		total += f.cfg.Weights[i]
		if best < 0 || f.current[i] > f.current[best] {
			best = i
		}
	}
	if best < 0 {
		return Item{}, false
	}
	f.current[best] -= total
	it := f.front[best][0]
	f.front[best][0] = Item{}
	f.front[best] = f.front[best][1:]
	return it, true
}

// refill routes URLs from the front queues to back queues until
// BackQueues hosts have one or the front queues are empty.
func (f *MercatorFrontier) refill() {
	for len(f.back) < f.cfg.BackQueues {
		it, ok := f.pullFront()
		if !ok {
			return
		}
		if q, ok := f.back[it.Host]; ok {
			q.items = append(q.items, it)
			continue
		}
		f.seq++
		q := &backQueue{host: it.Host, items: []Item{it}, nextAllowed: f.nextFor[it.Host], index: -1, seq: f.seq}
		f.back[it.Host] = q
		heap.Push(&f.ready, q)
	}
}

// Pop returns the next URL whose host may be contacted at now, and marks
// the host busy until Done.
func (f *MercatorFrontier) Pop(now time.Time) (Item, bool) {
	f.refill()
	if len(f.ready) == 0 || f.ready[0].nextAllowed.After(now) {
		return Item{}, false
	}
	q := heap.Pop(&f.ready).(*backQueue)
	it := q.items[0]
	q.items[0] = Item{}
	q.items = q.items[1:]
	q.busy = true
	f.size--
	return it, true
}

// Done marks host idle and sets when it may next be contacted (now plus its
// delay, from Politeness or a fixed delay). An emptied back queue is freed
// so another host can have it.
func (f *MercatorFrontier) Done(host string, nextAllowed time.Time) {
	f.nextFor[host] = nextAllowed
	q, ok := f.back[host]
	if !ok {
		return
	}
	q.busy = false
	q.nextAllowed = nextAllowed
	if len(q.items) == 0 {
		delete(f.back, host)
		return
	}
	heap.Push(&f.ready, q)
}

// NextReady is the earliest time a host with queued URLs may be
// contacted; ok is false when nothing is queued or every such host is busy.
func (f *MercatorFrontier) NextReady() (time.Time, bool) {
	f.refill()
	if len(f.ready) == 0 {
		return time.Time{}, false
	}
	return f.ready[0].nextAllowed, true
}

// Busy reports whether a URL of host is being fetched.
func (f *MercatorFrontier) Busy(host string) bool {
	q, ok := f.back[host]
	return ok && q.busy
}

// NextAllowed is when host may next be contacted (zero if never).
func (f *MercatorFrontier) NextAllowed(host string) time.Time { return f.nextFor[host] }

// Len is the number of queued URLs (front and back).
func (f *MercatorFrontier) Len() int { return f.size }

// BackQueueCount is the number of hosts that hold a back queue.
func (f *MercatorFrontier) BackQueueCount() int { return len(f.back) }

// FrontLen is the number of URLs waiting in each front queue.
func (f *MercatorFrontier) FrontLen() []int {
	out := make([]int, len(f.front))
	for i, q := range f.front {
		out[i] = len(q)
	}
	return out
}

// TakeHost removes every queued URL of host (front and back queues) for a
// hand-off to another node, with the host's next-allowed time. It refuses
// (ok false) while the host is busy: a host moves only between fetches, so
// its old and new owner can never both have a request in flight to it.
func (f *MercatorFrontier) TakeHost(host string) (items []Item, nextAllowed time.Time, ok bool) {
	if f.Busy(host) {
		return nil, time.Time{}, false
	}
	if q, ok := f.back[host]; ok {
		items = append(items, q.items...)
		if q.index >= 0 {
			heap.Remove(&f.ready, q.index)
		}
		delete(f.back, host)
	}
	for p := range f.front {
		kept := f.front[p][:0]
		for _, it := range f.front[p] {
			if it.Host == host {
				items = append(items, it)
			} else {
				kept = append(kept, it)
			}
		}
		for i := len(kept); i < len(f.front[p]); i++ {
			f.front[p][i] = Item{}
		}
		f.front[p] = kept
	}
	f.size -= len(items)
	nextAllowed = f.nextFor[host]
	delete(f.nextFor, host)
	return items, nextAllowed, true
}

// GiveHost receives a host from another node: its URLs go back through the
// front queues (keeping their priority) and its next-allowed time is kept.
func (f *MercatorFrontier) GiveHost(host string, items []Item, nextAllowed time.Time) {
	if nextAllowed.After(f.nextFor[host]) {
		f.nextFor[host] = nextAllowed
	}
	if q, ok := f.back[host]; ok && nextAllowed.After(q.nextAllowed) && !q.busy {
		q.nextAllowed = nextAllowed
		if q.index >= 0 {
			heap.Fix(&f.ready, q.index)
		}
	}
	for _, it := range items {
		f.Push(it)
	}
}

// hostHeap orders back queues by next-allowed time, then creation order.
type hostHeap []*backQueue

func (h hostHeap) Len() int { return len(h) }
func (h hostHeap) Less(i, j int) bool {
	if !h[i].nextAllowed.Equal(h[j].nextAllowed) {
		return h[i].nextAllowed.Before(h[j].nextAllowed)
	}
	return h[i].seq < h[j].seq
}
func (h hostHeap) Swap(i, j int) {
	h[i], h[j] = h[j], h[i]
	h[i].index, h[j].index = i, j
}
func (h *hostHeap) Push(x any) {
	q := x.(*backQueue)
	q.index = len(*h)
	*h = append(*h, q)
}
func (h *hostHeap) Pop() any {
	old := *h
	q := old[len(old)-1]
	old[len(old)-1] = nil
	q.index = -1
	*h = old[:len(old)-1]
	return q
}
