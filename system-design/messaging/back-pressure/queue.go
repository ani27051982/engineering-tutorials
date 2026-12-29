// The buffer between two stages, with the five things a full buffer can do:
// grow (unbounded, no back-pressure at all), make the producer wait
// (block: back-pressure propagates upstream), refuse the new item (drop
// newest, also called tail drop), make room by evicting the oldest item
// (drop oldest, head drop) or keep only a sample once it is getting full.
//
// The queue itself never reads a clock and never sleeps: Offer and Poll are
// plain data-structure operations, so the virtual-clock simulation and the
// real pipeline drive the same code. Put and Take add blocking on top for
// the real pipeline (with a context, so a waiting producer can give up).
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"fmt"
	"sync"
)

// Policy says what a full queue does with one more item.
type Policy int

const (
	// Unbounded never refuses: the queue grows until memory runs out.
	Unbounded Policy = iota
	// Block refuses with OfferFull, so the producer has to wait (Put waits).
	Block
	// DropNewest refuses the new item and counts it as dropped.
	DropNewest
	// DropOldest evicts the item at the head to make room for the new one.
	DropOldest
	// Sample admits one item in every SampleEvery once the queue is past
	// its watermark, and drops the newest when it is full.
	Sample
)

var policyNames = map[Policy]string{Unbounded: "unbounded", Block: "block", DropNewest: "drop-newest", DropOldest: "drop-oldest", Sample: "sample"}

func (p Policy) String() string {
	if s, ok := policyNames[p]; ok {
		return s
	}
	return fmt.Sprintf("policy(%d)", int(p))
}

// ParsePolicy reads a policy name as printed by String.
func ParsePolicy(s string) (Policy, error) {
	for p, name := range policyNames {
		if name == s {
			return p, nil
		}
	}
	return 0, fmt.Errorf("unknown policy %q (want unbounded, block, drop-newest, drop-oldest or sample)", s)
}

// OfferResult is what happened to an offered item.
type OfferResult int

const (
	// Accepted: the item is in the queue.
	Accepted OfferResult = iota
	// Full: the queue is full and its policy is Block; the item is not in
	// the queue and the caller still owns it.
	Full
	// DroppedNewest: the item was refused and is lost.
	DroppedNewest
	// AcceptedDroppedOldest: the item is in the queue and the oldest item
	// was evicted (returned by Offer) and is lost.
	AcceptedDroppedOldest
	// Sampled: the queue is past its watermark and this item was not the
	// one in SampleEvery that is kept; it is lost.
	Sampled
	// DroppedDiskError: a SpillQueue could not write the item to disk; it
	// is lost.
	DroppedDiskError
)

var offerNames = map[OfferResult]string{Accepted: "accepted", Full: "full", DroppedNewest: "dropped_newest",
	AcceptedDroppedOldest: "accepted_dropped_oldest", Sampled: "sampled", DroppedDiskError: "dropped_disk_error"}

func (r OfferResult) String() string { return offerNames[r] }

// Admitted reports whether the offered item is now in the queue.
func (r OfferResult) Admitted() bool { return r == Accepted || r == AcceptedDroppedOldest }

// QueueConfig configures a Queue.
type QueueConfig struct {
	Name     string
	Capacity int // ignored by Unbounded; must be > 0 otherwise
	Policy   Policy
	// SampleWatermark is the fill level (0..1) from which Sample starts
	// thinning (default 0.5).
	SampleWatermark float64
	// SampleEvery keeps one offered item in this many past the watermark
	// (default 4).
	SampleEvery int
}

// QueueStats counts what a queue did.
type QueueStats struct {
	Name          string `json:"name"`
	Policy        string `json:"policy"`
	Capacity      int    `json:"capacity"`
	Depth         int    `json:"depth"`
	PeakDepth     int    `json:"peak_depth"`
	Accepted      uint64 `json:"accepted"`
	Refused       uint64 `json:"refused_full"` // Full answers: each Offer, and each try of a waiting Put, that found it full
	DroppedNewest uint64 `json:"dropped_newest"`
	DroppedOldest uint64 `json:"dropped_oldest"`
	Sampled       uint64 `json:"sampled_out"`
	Taken         uint64 `json:"taken"`
}

// Dropped is every item the queue lost.
func (s QueueStats) Dropped() uint64 { return s.DroppedNewest + s.DroppedOldest + s.Sampled }

// Queue is a FIFO buffer with an overflow policy. It is safe for
// concurrent use.
type Queue[T any] struct {
	cfg     QueueConfig
	mu      sync.Mutex
	d       deque[T]
	stats   QueueStats
	counter int           // Sample: offers seen past the watermark
	changed chan struct{} // closed and replaced on every change
}

// NewQueue builds a queue. It panics on a bounded policy without capacity.
func NewQueue[T any](cfg QueueConfig) *Queue[T] {
	if cfg.Policy != Unbounded && cfg.Capacity <= 0 {
		panic(fmt.Sprintf("backpressure: queue %q with policy %s needs a capacity", cfg.Name, cfg.Policy))
	}
	if cfg.SampleWatermark <= 0 || cfg.SampleWatermark > 1 {
		cfg.SampleWatermark = 0.5
	}
	if cfg.SampleEvery <= 0 {
		cfg.SampleEvery = 4
	}
	q := &Queue[T]{cfg: cfg, changed: make(chan struct{})}
	q.stats = QueueStats{Name: cfg.Name, Policy: cfg.Policy.String(), Capacity: cfg.Capacity}
	if cfg.Policy == Unbounded {
		q.stats.Capacity = 0
	}
	return q
}

// Config returns the queue's configuration.
func (q *Queue[T]) Config() QueueConfig { return q.cfg }

func (q *Queue[T]) notify() {
	close(q.changed)
	q.changed = make(chan struct{})
}

func (q *Queue[T]) push(item T) {
	q.d.pushBack(item)
	q.stats.Accepted++
	if n := q.d.len(); n > q.stats.PeakDepth {
		q.stats.PeakDepth = n
	}
}

// Offer tries to add item without waiting. With AcceptedDroppedOldest the
// evicted item is returned (so the caller can count or log it).
func (q *Queue[T]) Offer(item T) (OfferResult, T) {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.offerLocked(item)
}

func (q *Queue[T]) offerLocked(item T) (OfferResult, T) {
	var zero T
	n, c := q.d.len(), q.cfg.Capacity
	switch q.cfg.Policy {
	case Unbounded:
		q.push(item)
	case Block:
		if n >= c {
			q.stats.Refused++
			return Full, zero
		}
		q.push(item)
	case DropNewest:
		if n >= c {
			q.stats.DroppedNewest++
			return DroppedNewest, zero
		}
		q.push(item)
	case DropOldest:
		if n >= c {
			old := q.d.popFront()
			q.stats.DroppedOldest++
			q.push(item)
			q.notify()
			return AcceptedDroppedOldest, old
		}
		q.push(item)
	case Sample:
		if n >= c {
			q.stats.DroppedNewest++
			return DroppedNewest, zero
		}
		if float64(n) >= q.cfg.SampleWatermark*float64(c) {
			q.counter++
			if q.counter%q.cfg.SampleEvery != 0 {
				q.stats.Sampled++
				return Sampled, zero
			}
		} else {
			q.counter = 0
		}
		q.push(item)
	}
	q.notify()
	return Accepted, zero
}

// Poll removes and returns the oldest item without waiting.
func (q *Queue[T]) Poll() (T, bool) {
	q.mu.Lock()
	defer q.mu.Unlock()
	if q.d.len() == 0 {
		var zero T
		return zero, false
	}
	item := q.d.popFront()
	q.stats.Taken++
	q.notify()
	return item, true
}

// Put offers item and, while a Block queue is full, waits for room or for
// ctx to end (then it returns Full and ctx.Err()). Other policies never wait.
func (q *Queue[T]) Put(ctx context.Context, item T) (OfferResult, error) {
	for {
		q.mu.Lock()
		res, _ := q.offerLocked(item)
		ch := q.changed
		q.mu.Unlock()
		if res != Full {
			return res, nil
		}
		select {
		case <-ch:
		case <-ctx.Done():
			return Full, ctx.Err()
		}
	}
}

// Take waits for an item or for ctx to end.
func (q *Queue[T]) Take(ctx context.Context) (T, error) {
	for {
		q.mu.Lock()
		if q.d.len() > 0 {
			item := q.d.popFront()
			q.stats.Taken++
			q.notify()
			q.mu.Unlock()
			return item, nil
		}
		ch := q.changed
		q.mu.Unlock()
		select {
		case <-ch:
		case <-ctx.Done():
			var zero T
			return zero, ctx.Err()
		}
	}
}

// Len returns the number of items in the queue.
func (q *Queue[T]) Len() int {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.d.len()
}

// Cap returns the capacity (0 for Unbounded).
func (q *Queue[T]) Cap() int { return q.stats.Capacity }

// Full reports whether a Block queue would refuse an offer now.
func (q *Queue[T]) Full() bool {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.cfg.Policy != Unbounded && q.d.len() >= q.cfg.Capacity
}

// Stats returns a copy of the counters.
func (q *Queue[T]) Stats() QueueStats {
	q.mu.Lock()
	defer q.mu.Unlock()
	s := q.stats
	s.Depth = q.d.len()
	return s
}

// Items returns a copy of the queued items, oldest first.
func (q *Queue[T]) Items() []T {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.d.items()
}

// deque is a growable ring buffer.
type deque[T any] struct {
	buf        []T
	head, size int
}

func (d *deque[T]) len() int { return d.size }

func (d *deque[T]) pushBack(x T) {
	if d.size == len(d.buf) {
		n := 2 * len(d.buf)
		if n < 8 {
			n = 8
		}
		nb := make([]T, n)
		for i := 0; i < d.size; i++ {
			nb[i] = d.buf[(d.head+i)%len(d.buf)]
		}
		d.buf, d.head = nb, 0
	}
	d.buf[(d.head+d.size)%len(d.buf)] = x
	d.size++
}

func (d *deque[T]) popFront() T {
	var zero T
	x := d.buf[d.head]
	d.buf[d.head] = zero
	d.head = (d.head + 1) % len(d.buf)
	d.size--
	return x
}

func (d *deque[T]) front() T { return d.buf[d.head] }

func (d *deque[T]) items() []T {
	out := make([]T, d.size)
	for i := 0; i < d.size; i++ {
		out[i] = d.buf[(d.head+i)%len(d.buf)]
	}
	return out
}
