// Limiter makes a Core usable from many goroutines: a request either gets
// a permit at once, waits in the Core's queue until Release hands it a
// worker, or is shed. Sharded keeps one Limiter per shard, so a hot shard
// sheds its own traffic instead of filling a global limit that the cold
// shards share.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"context"
	"fmt"
	"sync"
	"time"
)

// ShedError is returned by Acquire when the request was shed.
type ShedError struct{ Reason Reason }

func (e *ShedError) Error() string { return fmt.Sprintf("shed: %s", e.Reason) }

type grant struct {
	ok     bool
	reason Reason
}

type notice struct {
	ch chan grant
	g  grant
}

// Limiter is a Core with a lock and a wake-up channel per queued request.
type Limiter struct {
	mu      sync.Mutex
	core    *Core
	clock   Clock
	waiters map[*Request]chan grant
}

// NewLimiter builds a limiter; a nil clock means the wall clock.
func NewLimiter(cfg Config, clock Clock) (*Limiter, error) {
	core, err := NewCore(cfg)
	if err != nil {
		return nil, err
	}
	return &Limiter{core: core, clock: clockOrReal(clock), waiters: map[*Request]chan grant{}}, nil
}

// Permit is a worker slot. Release it exactly once (extra calls are ignored).
type Permit struct {
	l         *Limiter
	r         *Request
	once      sync.Once
	QueueWait time.Duration // how long the request waited for the slot
}

// Release frees the slot and wakes the next queued request.
func (p *Permit) Release() {
	p.once.Do(func() { p.l.release(p.r) })
}

func (l *Limiter) collect(dropped []Drop, out []notice) []notice {
	for _, d := range dropped {
		if ch, ok := l.waiters[d.Req]; ok {
			delete(l.waiters, d.Req)
			out = append(out, notice{ch, grant{reason: d.Reason}})
		}
	}
	return out
}

func deliver(ns []notice) {
	for _, n := range ns {
		n.ch <- n.g // buffered (1) and sent once: never blocks
	}
}

// Acquire admits r, waits for a worker, or sheds it. While queued it
// returns early if ctx ends (the client went away), with ReasonCancelled.
func (l *Limiter) Acquire(ctx context.Context, r *Request) (*Permit, error) {
	l.mu.Lock()
	a := l.core.Arrive(r, l.clock.Now())
	var ch chan grant
	if a.Decision == Queued {
		ch = make(chan grant, 1)
		l.waiters[r] = ch
	}
	ns := l.collect(a.Dropped, nil)
	l.mu.Unlock()
	deliver(ns)

	switch a.Decision {
	case Admitted:
		return &Permit{l: l, r: r}, nil
	case Rejected:
		return nil, &ShedError{Reason: a.Reason}
	}
	select {
	case g := <-ch:
		return l.granted(r, g)
	case <-ctx.Done():
	}
	l.mu.Lock()
	cancelled := l.core.Cancel(r, l.clock.Now())
	if cancelled {
		delete(l.waiters, r)
	}
	l.mu.Unlock()
	if cancelled {
		return nil, &ShedError{Reason: ReasonCancelled}
	}
	// Lost the race: Release or a drop already decided; take its answer.
	g := <-ch
	if g.ok {
		p := &Permit{l: l, r: r}
		p.Release()
		return nil, &ShedError{Reason: ReasonCancelled}
	}
	return nil, &ShedError{Reason: g.reason}
}

func (l *Limiter) granted(r *Request, g grant) (*Permit, error) {
	if !g.ok {
		return nil, &ShedError{Reason: g.reason}
	}
	return &Permit{l: l, r: r, QueueWait: l.clock.Now().Sub(r.enqueued)}, nil
}

func (l *Limiter) release(r *Request) {
	l.mu.Lock()
	next, dropped := l.core.Release(r, l.clock.Now())
	ns := l.collect(dropped, nil)
	if next != nil {
		if ch, ok := l.waiters[next]; ok {
			delete(l.waiters, next)
			ns = append(ns, notice{ch, grant{ok: true}})
		}
	}
	l.mu.Unlock()
	deliver(ns)
}

// Snapshot returns the Core's state.
func (l *Limiter) Snapshot() Snapshot {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.core.Snapshot(l.clock.Now())
}

// Counters returns the Core's counters.
func (l *Limiter) Counters() Counters {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.core.Counters()
}

// Sharded routes each request to the limiter of its shard. With perShard
// false there is one limiter for everything (the global limit).
type Sharded struct {
	limiters []*Limiter
	perShard bool
}

// NewSharded splits cfg.Workers and cfg.MaxQueue evenly over shards when
// perShard is true; the first shards get what is left over. A shard gets at
// least one worker, so with more shards than workers the total is larger
// than cfg.Workers.
func NewSharded(cfg Config, shards int, perShard bool, clock Clock) (*Sharded, error) {
	if shards < 1 {
		shards = 1
	}
	s := &Sharded{perShard: perShard && shards > 1}
	n := 1
	if s.perShard {
		n = shards
	}
	for i := 0; i < n; i++ {
		c := cfg
		if s.perShard {
			c.Workers = share(cfg.Workers, shards, i)
			if cfg.MaxQueue > 0 {
				c.MaxQueue = share(cfg.MaxQueue, shards, i)
			}
		}
		l, err := NewLimiter(c, clock)
		if err != nil {
			return nil, err
		}
		s.limiters = append(s.limiters, l)
	}
	return s, nil
}

// share is part i of total split over n, at least 1 (a total below 1 stays
// as it is, for Validate to refuse).
func share(total, n, i int) int {
	if total < 1 {
		return total
	}
	part := total / n
	if i < total%n {
		part++
	}
	return max(1, part)
}

// For returns the limiter that serves shard.
func (s *Sharded) For(shard int) *Limiter {
	if !s.perShard {
		return s.limiters[0]
	}
	return s.limiters[((shard%len(s.limiters))+len(s.limiters))%len(s.limiters)]
}

// Limiters returns every limiter (one, or one per shard).
func (s *Sharded) Limiters() []*Limiter { return s.limiters }

// PerShard reports whether each shard has its own limiter.
func (s *Sharded) PerShard() bool { return s.perShard }
