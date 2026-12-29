// Leaky-bucket rate limiter that admits requests into a draining queue and
// reports each one's delay, using GCRA-style integer arithmetic.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"context"
	"time"
)

// LeakyBucket models a queue of capacity Capacity that drains at Rate
// requests per second. A request is admitted if the queue has room, and is
// told how long it will wait (Decision.Delay) before being processed.
//
// When to pick it: you need a smooth, constant output rate, for example
// feeding a downstream that can handle exactly 100 writes/s, or shaping
// outbound calls to a third-party API. Unlike the token bucket it never
// lets a burst through to the backend: bursts are queued, not forwarded.
// The price is added latency for queued requests.
//
// The queue is represented by its "water level", stored as the time it
// will take to drain (integer nanoseconds, so no float drift), and drained
// lazily from elapsed time: no goroutine or real queue is needed to make
// the admission decision. This is the same arithmetic as GCRA, the
// algorithm behind many Redis rate limiters.
type LeakyBucket struct {
	capacity int
	interval time.Duration // time to drain one request
	clock    Clock
	keys     keyed[leakyState]
}

type leakyState struct {
	backlog time.Duration // time until the queue is empty
	last    time.Time
}

// NewLeakyBucket creates a leaky-bucket limiter.
func NewLeakyBucket(capacity int, ratePerSecond float64, clock Clock) *LeakyBucket {
	return &LeakyBucket{capacity: capacity, interval: perRequest(ratePerSecond, capacity), clock: clock}
}

// Wait holds an admitted request in the queue for delay (Decision.Delay).
// This is what turns a burst into a steady stream: Allow only computes the
// delay. It returns early with ctx's error if the caller gives up.
func (l *LeakyBucket) Wait(ctx context.Context, delay time.Duration) error {
	if s, ok := l.clock.(Sleeper); ok {
		return s.Sleep(ctx, delay)
	}
	return SystemClock{}.Sleep(ctx, delay)
}

// Allow implements Limiter.
func (l *LeakyBucket) Allow(key string) Decision {
	now := l.clock.Now()
	full := time.Duration(l.capacity) * l.interval
	l.keys.mu.Lock()
	defer l.keys.mu.Unlock()
	s := l.keys.get(key)
	if elapsed := now.Sub(s.last); elapsed > 0 {
		s.backlog = max(0, s.backlog-elapsed)
		s.last = now
	}
	if s.backlog+l.interval > full {
		// Room appears when enough has leaked for one more request to fit.
		return Decision{Limit: l.capacity, RetryAfter: s.backlog + l.interval - full, Reset: s.backlog}
	}
	// This request is processed once everything ahead of it has drained.
	delay := s.backlog
	s.backlog += l.interval
	return Decision{Allowed: true, Limit: l.capacity, Remaining: int((full - s.backlog) / l.interval), Delay: delay,
		Reset: s.backlog}
}
