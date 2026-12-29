// Core is the admission controller of one server (or one shard): a fixed
// number of workers, a bounded queue, and the rules that decide, for every
// arriving request, whether it starts now, waits, or is shed at once with a
// cheap 503. Every strategy of the lesson is a Config of this one type:
//
//   - no shedding: an unbounded FIFO queue, nothing is ever refused;
//   - max in-flight: workers plus a short queue, then a fast 503;
//   - deadlines: requests whose propagated client deadline has passed (or
//     cannot be met given their cost) are refused at arrival, and dropped
//     from the queue at the next arrival or release, before any work starts;
//   - CoDel-style queue management (the variant Facebook described): when
//     the queue has not been empty for Interval, a request may wait at most
//     Target, otherwise at most Interval;
//   - adaptive LIFO: while the queue is standing, serve the newest request
//     first, because the oldest ones are the likeliest to be abandoned;
//   - priority classes with per-class budgets, and eviction of a less
//     important queued request when a more important one finds the queue
//     full;
//   - per-tenant fair share, so one tenant cannot hold every slot;
//   - cost-aware shedding: expensive requests are refused first once the
//     server is busy.
//
// Core takes the time as an argument and never sleeps, so the same code runs
// in the HTTP service (through Limiter) and in the virtual-clock simulation.
// It is not safe for concurrent use; Limiter adds the lock.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"container/heap"
	"errors"
	"fmt"
	"math"
	"time"
)

// Config selects the shedding strategy. The zero value of every optional
// field turns that feature off.
type Config struct {
	// Workers is how many requests are served at once (the concurrency limit).
	Workers int
	// MaxQueue is how many requests may wait for a worker. Negative means
	// unbounded: the server never refuses anything (the collapse baseline).
	MaxQueue int

	// Deadlines honours the client deadline propagated with each request: a
	// request is refused at arrival, or dropped from the queue at the next
	// arrival or release, once now + Cost x CostUnit is past its deadline.
	Deadlines bool
	// CostUnit is the expected service time of cost 1 (0: only drop
	// requests whose deadline has already passed).
	CostUnit time.Duration

	// CoDel bounds the time in the queue: Interval normally, Target once the
	// queue has not been empty for Interval (a standing queue).
	CoDel    bool
	Target   time.Duration // default 5 ms
	Interval time.Duration // default 100 ms
	// AdaptiveLIFO serves the newest queued request first while the queue
	// is standing (uses Interval to detect it).
	AdaptiveLIFO bool

	// Priority serves the most important class first, enforces ClassLimits
	// and lets a request evict a less important one from a full queue.
	Priority bool
	// ClassLimits[c] is the share of capacity (Workers + MaxQueue) that may
	// be held when a request of class c is admitted. Zero value:
	// DefaultClassLimits.
	ClassLimits [numClasses]float64

	// TenantBurst turns on per-tenant fairness: a tenant may hold at most
	// ceil(capacity x TenantBurst / active tenants) slots (workers plus queue).
	TenantBurst float64

	// ExpensiveCost and ExpensiveShedAt turn on cost-aware shedding: a
	// request with Cost >= ExpensiveCost is refused once the server holds
	// ExpensiveShedAt x capacity requests.
	ExpensiveCost   float64
	ExpensiveShedAt float64
}

// DefaultClassLimits lets critical requests use everything, normal ones
// 90% of capacity, background ones 60% and retries 50%: as the server
// fills up, retries are refused first, then background work, then normal
// traffic, and checkout last.
var DefaultClassLimits = [numClasses]float64{1.0, 0.9, 0.6, 0.5}

// Bounded reports whether the queue has a limit.
func (c Config) Bounded() bool { return c.MaxQueue >= 0 }

// Capacity is Workers + MaxQueue (0 when the queue is unbounded).
func (c Config) Capacity() int {
	if !c.Bounded() {
		return 0
	}
	return c.Workers + c.MaxQueue
}

// Validate checks the config and fills defaults.
func (c *Config) Validate() error {
	if c.Workers < 1 {
		return errors.New("shedding: Workers must be at least 1")
	}
	if !c.Bounded() && (c.Priority || c.TenantBurst > 0 || c.ExpensiveCost > 0) {
		return errors.New("shedding: priority, tenant and cost shedding need a bounded queue (MaxQueue >= 0)")
	}
	if c.CoDel || c.AdaptiveLIFO {
		if c.Target <= 0 {
			c.Target = 5 * time.Millisecond
		}
		if c.Interval <= 0 {
			c.Interval = 100 * time.Millisecond
		}
		if c.Target > c.Interval {
			return fmt.Errorf("shedding: Target %v is longer than Interval %v", c.Target, c.Interval)
		}
	}
	if c.ClassLimits == ([numClasses]float64{}) {
		c.ClassLimits = DefaultClassLimits
	}
	return nil
}

// Decision is what Arrive decided for the arriving request.
type Decision int

// The three outcomes of Arrive.
const (
	Admitted Decision = iota // a worker is free: start now
	Queued                   // wait for Release to start it (or drop it)
	Rejected                 // shed now: answer 503 without doing any work
)

func (d Decision) String() string {
	return [...]string{"admitted", "queued", "rejected"}[d]
}

// Admission is the result of Arrive.
type Admission struct {
	Decision Decision
	Reason   Reason // set when Rejected
	// Dropped are other requests shed as a side effect: queue entries that
	// expired, or a less important request evicted to make room.
	Dropped []Drop
}

// Counters are cumulative per class.
type Counters struct {
	Arrived [numClasses]uint64
	Started [numClasses]uint64
	Shed    [numClasses]map[Reason]uint64
}

// ShedTotal sums every shed request.
func (c *Counters) ShedTotal() uint64 {
	var t uint64
	for _, m := range c.Shed {
		for _, v := range m {
			t += v
		}
	}
	return t
}

// Core is one admission controller. Build it with NewCore.
type Core struct {
	cfg       Config
	busy      int
	q         [numClasses]deque // without Priority only q[0] is used
	queued    int
	due       startHeap      // queued requests with a deadline, the most urgent on top
	tenants   map[string]int // slots held (busy + queued) per tenant
	lastEmpty time.Time
	counters  Counters
}

// NewCore validates cfg and builds a Core.
func NewCore(cfg Config) (*Core, error) {
	if err := cfg.Validate(); err != nil {
		return nil, err
	}
	c := &Core{cfg: cfg, tenants: map[string]int{}}
	for i := range c.counters.Shed {
		c.counters.Shed[i] = map[Reason]uint64{}
	}
	return c, nil
}

// MustCore is NewCore that panics on a bad config (for tests and examples).
func MustCore(cfg Config) *Core {
	c, err := NewCore(cfg)
	if err != nil {
		panic(err)
	}
	return c
}

// Config returns the validated config.
func (c *Core) Config() Config { return c.cfg }

func (c *Core) qIndex(r *Request) int {
	if c.cfg.Priority {
		return int(r.Class)
	}
	return 0
}

func (c *Core) init(now time.Time) {
	if c.lastEmpty.IsZero() {
		c.lastEmpty = now
	}
}

func (c *Core) observeEmpty(now time.Time) {
	if c.queued == 0 {
		c.lastEmpty = now
	}
}

// Standing reports whether the queue has not been empty for Interval: the
// server is overloaded, CoDel switches to the short Target and adaptive
// LIFO serves the newest request first.
func (c *Core) Standing(now time.Time) bool {
	if !(c.cfg.CoDel || c.cfg.AdaptiveLIFO) || c.queued == 0 || c.lastEmpty.IsZero() {
		return false
	}
	return now.Sub(c.lastEmpty) > c.cfg.Interval
}

// MaxWait is how long a request may wait in the queue now (CoDel only).
func (c *Core) MaxWait(now time.Time) time.Duration {
	if c.Standing(now) {
		return c.cfg.Target
	}
	return c.cfg.Interval
}

func (c *Core) cannotMeet(r *Request, now time.Time) bool {
	if r.Deadline.IsZero() {
		return false
	}
	return !now.Before(c.lastStart(r))
}

// lastStart is the moment from which r can no longer finish in time.
func (c *Core) lastStart(r *Request) time.Time {
	return r.Deadline.Add(-time.Duration(r.Cost * float64(c.cfg.CostUnit)))
}

// dropReason says why a queued request must be dropped now ("" to keep it).
func (c *Core) dropReason(r *Request, now time.Time, maxWait time.Duration) Reason {
	if c.cfg.Deadlines && c.cannotMeet(r, now) {
		return ReasonDeadline
	}
	if c.cfg.CoDel && now.Sub(r.enqueued) > maxWait {
		return ReasonQueueTimeout
	}
	return ""
}

func (c *Core) hold(r *Request) {
	r.held = true
	c.tenants[r.Tenant]++
}

func (c *Core) unhold(r *Request) {
	if !r.held {
		return
	}
	r.held = false
	if c.tenants[r.Tenant] <= 1 {
		delete(c.tenants, r.Tenant)
	} else {
		c.tenants[r.Tenant]--
	}
}

func (c *Core) shed(r *Request, reason Reason) {
	c.counters.Shed[r.Class][reason]++
}

// unqueue does the bookkeeping for a request that left its deque.
func (c *Core) unqueue(r *Request) {
	r.queued = false
	c.queued--
	if r.heapPos > 0 {
		heap.Remove(&c.due, r.heapPos-1)
	}
}

func (c *Core) dropQueued(r *Request, reason Reason) Drop {
	c.unqueue(r)
	c.unhold(r)
	c.shed(r, reason)
	return Drop{Req: r, Reason: reason}
}

// sweep drops every expired request. The front (the oldest end) of a queue
// is where waits run out: with LIFO it is never served while the queue
// stands, so without the sweep its requests would sit there until the queue
// emptied. Deadlines can run out anywhere in the queue (a costly request or
// an impatient client behind a patient one), so those come from a heap.
func (c *Core) sweep(now time.Time) []Drop {
	if !c.cfg.Deadlines && !c.cfg.CoDel {
		return nil
	}
	var out []Drop
	maxWait := c.MaxWait(now)
	for i := range c.q {
		for c.q[i].len() > 0 {
			r := c.q[i].front()
			reason := c.dropReason(r, now, maxWait)
			if reason == "" {
				break
			}
			c.q[i].popFront()
			out = append(out, c.dropQueued(r, reason))
		}
	}
	for len(c.due) > 0 && !now.Before(c.due[0].startBy) {
		r := c.due[0]
		c.q[c.qIndex(r)].remove(r)
		out = append(out, c.dropQueued(r, ReasonDeadline))
	}
	return out
}

func (c *Core) start(r *Request) {
	c.busy++
	c.counters.Started[r.Class]++
}

// Arrive decides what to do with an arriving request.
func (c *Core) Arrive(r *Request, now time.Time) Admission {
	c.init(now)
	if r.Arrival.IsZero() {
		r.Arrival = now
	}
	c.counters.Arrived[r.Class]++
	a := Admission{Dropped: c.sweep(now)}
	c.observeEmpty(now)
	reject := func(reason Reason) Admission {
		c.shed(r, reason)
		a.Decision, a.Reason = Rejected, reason
		return a
	}

	if c.cfg.Deadlines && c.cannotMeet(r, now) {
		return reject(ReasonDeadline)
	}
	held := c.busy + c.queued
	if c.cfg.Bounded() {
		capacity := float64(c.cfg.Capacity())
		if c.cfg.TenantBurst > 0 {
			active := len(c.tenants)
			if c.tenants[r.Tenant] == 0 {
				active++
			}
			limit := int(math.Ceil(capacity * c.cfg.TenantBurst / float64(active)))
			if c.tenants[r.Tenant]+1 > limit {
				return reject(ReasonTenant)
			}
		}
		if c.cfg.ExpensiveCost > 0 && r.Cost >= c.cfg.ExpensiveCost && float64(held) >= c.cfg.ExpensiveShedAt*capacity {
			return reject(ReasonExpensive)
		}
		if c.cfg.Priority {
			if limit := c.cfg.ClassLimits[r.Class]; limit < 1 && float64(held+1) > limit*capacity {
				return reject(ReasonClassBudget)
			}
		}
	}

	if c.busy < c.cfg.Workers && c.queued == 0 {
		c.hold(r)
		c.start(r)
		a.Decision = Admitted
		return a
	}
	if !c.cfg.Bounded() || c.queued < c.cfg.MaxQueue {
		c.enqueue(r, now)
		a.Decision = Queued
		return a
	}
	if c.cfg.Priority {
		for cls := numClasses - 1; cls > r.Class; cls-- {
			if c.q[cls].len() == 0 {
				continue
			}
			victim := c.q[cls].popBack() // the newest of the least important class
			a.Dropped = append(a.Dropped, c.dropQueued(victim, ReasonEvicted))
			c.enqueue(r, now)
			a.Decision = Queued
			return a
		}
	}
	return reject(ReasonConcurrency)
}

func (c *Core) enqueue(r *Request, now time.Time) {
	c.hold(r)
	r.enqueued = now
	r.queued = true
	c.q[c.qIndex(r)].pushBack(r)
	c.queued++
	if c.cfg.Deadlines && !r.Deadline.IsZero() {
		r.startBy = c.lastStart(r)
		heap.Push(&c.due, r)
	}
}

// Release frees the worker that served r and starts the next queued
// request, if any. dropped are queued requests shed on the way.
func (c *Core) Release(r *Request, now time.Time) (next *Request, dropped []Drop) {
	c.init(now)
	if c.busy > 0 {
		c.busy--
	}
	c.unhold(r)
	return c.dispatch(now)
}

func (c *Core) dispatch(now time.Time) (next *Request, dropped []Drop) {
	dropped = c.sweep(now)
	for c.busy < c.cfg.Workers && c.queued > 0 {
		maxWait := c.MaxWait(now)
		lifo := c.cfg.AdaptiveLIFO && c.Standing(now)
		var cand *Request
		for i := range c.q {
			if c.q[i].len() == 0 {
				continue
			}
			if lifo {
				cand = c.q[i].popBack()
			} else {
				cand = c.q[i].popFront()
			}
			break
		}
		if reason := c.dropReason(cand, now, maxWait); reason != "" {
			dropped = append(dropped, c.dropQueued(cand, reason))
			continue
		}
		c.unqueue(cand)
		c.start(cand)
		next = cand
		break
	}
	c.observeEmpty(now)
	return next, dropped
}

// Cancel removes a queued request whose client went away. It returns false
// if r is not queued (it was started or dropped already).
func (c *Core) Cancel(r *Request, now time.Time) bool {
	if !r.queued {
		return false
	}
	if !c.q[c.qIndex(r)].remove(r) {
		return false
	}
	c.dropQueued(r, ReasonCancelled)
	c.observeEmpty(now)
	return true
}

// Snapshot is the state of a Core at one moment.
type Snapshot struct {
	Busy          int            `json:"busy"`
	Workers       int            `json:"workers"`
	Queued        int            `json:"queued"`
	QueuedByClass map[string]int `json:"queued_by_class"`
	Capacity      int            `json:"capacity"`
	Standing      bool           `json:"standing_queue"`
	MaxWaitMs     float64        `json:"max_wait_ms,omitempty"`
	OldestWaitMs  float64        `json:"oldest_wait_ms"`
	Tenants       map[string]int `json:"tenants,omitempty"`
}

// Snapshot returns the current state.
func (c *Core) Snapshot(now time.Time) Snapshot {
	s := Snapshot{Busy: c.busy, Workers: c.cfg.Workers, Queued: c.queued, QueuedByClass: map[string]int{},
		Capacity: c.cfg.Capacity(), Standing: c.Standing(now), Tenants: map[string]int{}}
	if c.cfg.CoDel {
		s.MaxWaitMs = ms(c.MaxWait(now))
	}
	for i := range c.q {
		if n := c.q[i].len(); n > 0 {
			cls := Class(i)
			if !c.cfg.Priority {
				// one shared queue: count each request under its own class
				for _, r := range c.q[i].items[c.q[i].head:] {
					s.QueuedByClass[r.Class.String()]++
				}
			} else {
				s.QueuedByClass[cls.String()] = n
			}
			if w := ms(now.Sub(c.q[i].front().enqueued)); w > s.OldestWaitMs {
				s.OldestWaitMs = w
			}
		}
	}
	for t, n := range c.tenants {
		s.Tenants[t] = n
	}
	return s
}

// Busy is the number of requests being served.
func (c *Core) Busy() int { return c.busy }

// Queued is the number of requests waiting.
func (c *Core) Queued() int { return c.queued }

// Counters returns a copy of the cumulative counters.
func (c *Core) Counters() Counters {
	out := Counters{Arrived: c.counters.Arrived, Started: c.counters.Started}
	for i, m := range c.counters.Shed {
		out.Shed[i] = map[Reason]uint64{}
		for k, v := range m {
			out.Shed[i][k] = v
		}
	}
	return out
}

func ms(d time.Duration) float64 { return math.Round(float64(d)/1e3) / 1e3 }

// startHeap orders queued requests by startBy (container/heap), so finding
// the ones that can no longer finish does not need a walk over the queue.
type startHeap []*Request

func (h startHeap) Len() int           { return len(h) }
func (h startHeap) Less(i, j int) bool { return h[i].startBy.Before(h[j].startBy) }
func (h startHeap) Swap(i, j int) {
	h[i], h[j] = h[j], h[i]
	h[i].heapPos, h[j].heapPos = i+1, j+1
}
func (h *startHeap) Push(x any) {
	r := x.(*Request)
	*h = append(*h, r)
	r.heapPos = len(*h)
}
func (h *startHeap) Pop() any {
	old := *h
	r := old[len(old)-1]
	old[len(old)-1] = nil
	*h = old[:len(old)-1]
	r.heapPos = 0
	return r
}

// deque is a slice-backed double-ended queue of requests.
type deque struct {
	items []*Request
	head  int
}

func (d *deque) len() int            { return len(d.items) - d.head }
func (d *deque) pushBack(r *Request) { d.items = append(d.items, r) }
func (d *deque) front() *Request     { return d.items[d.head] }

func (d *deque) popFront() *Request {
	r := d.items[d.head]
	d.items[d.head] = nil
	d.head++
	d.compact()
	return r
}

func (d *deque) popBack() *Request {
	n := len(d.items) - 1
	r := d.items[n]
	d.items[n] = nil
	d.items = d.items[:n]
	d.compact()
	return r
}

func (d *deque) remove(r *Request) bool {
	for i := d.head; i < len(d.items); i++ {
		if d.items[i] == r {
			copy(d.items[i:], d.items[i+1:])
			d.items[len(d.items)-1] = nil
			d.items = d.items[:len(d.items)-1]
			d.compact()
			return true
		}
	}
	return false
}

// compact keeps the backing array from growing without bound when the
// queue is used as a FIFO for a long time.
func (d *deque) compact() {
	if d.len() == 0 {
		d.items, d.head = d.items[:0], 0
		return
	}
	if d.head > 1024 && d.head*2 > len(d.items) {
		n := copy(d.items, d.items[d.head:])
		for i := n; i < len(d.items); i++ {
			d.items[i] = nil
		}
		d.items, d.head = d.items[:n], 0
	}
}
