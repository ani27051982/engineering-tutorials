// Package ratelimit is a teaching implementation of rate limiting.
//
// Six algorithms share one Limiter interface: fixed window, sliding window
// log, sliding window counter, token bucket, leaky bucket and GCRA. Every limiter
// keeps independent state per key (a client id, an API key, an IP), reads
// time only through an injected Clock, and is safe for concurrent use.
// Middleware turns any of them into HTTP 429 responses with Retry-After and
// the RateLimit-* headers. The distributed/ package runs the same ideas
// across a fleet of gateway nodes that share a central store.
//
// Author: Animesh Kumar Dubey
package ratelimit

import (
	"context"
	"sync"
	"time"
)

// Clock is the source of time. Injecting it lets tests jump forward by
// exactly 999 ms instead of sleeping and hoping.
type Clock interface {
	Now() time.Time
}

// Sleeper is the optional other half of a Clock: how to wait on it.
// LeakyBucket.Wait uses it, so a test on a FakeClock never really waits.
type Sleeper interface {
	// Sleep returns after d, or earlier with ctx's error when ctx ends.
	Sleep(ctx context.Context, d time.Duration) error
}

// SystemClock is the real wall clock.
type SystemClock struct{}

// Now implements Clock.
func (SystemClock) Now() time.Time { return time.Now() }

// Sleep implements Sleeper with a timer that is stopped when ctx ends.
func (SystemClock) Sleep(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// FakeClock is a manually advanced clock for tests and examples.
// It is safe for concurrent use.
type FakeClock struct {
	mu sync.Mutex
	t  time.Time
}

// NewFakeClock returns a clock frozen at start.
func NewFakeClock(start time.Time) *FakeClock { return &FakeClock{t: start} }

// Now implements Clock.
func (f *FakeClock) Now() time.Time {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t
}

// Advance moves the clock forward (or backward, for negative d).
func (f *FakeClock) Advance(d time.Duration) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.t = f.t.Add(d)
}

// Sleep implements Sleeper without waiting: on a manual clock only Advance
// moves the time.
func (f *FakeClock) Sleep(ctx context.Context, _ time.Duration) error { return ctx.Err() }

// Decision is the outcome of one Allow call.
type Decision struct {
	// Allowed is true if the request may proceed.
	Allowed bool
	// Limit is the configured maximum (requests per window, or bucket size).
	Limit int
	// Remaining is how many more requests would be allowed right now.
	Remaining int
	// RetryAfter is how long a rejected client should wait before the next
	// attempt can succeed. Zero when Allowed.
	RetryAfter time.Duration
	// Delay is only set by LeakyBucket: how long an admitted request waits
	// in the queue before it is processed. Whoever calls Allow has to wait
	// that long (LeakyBucket.Wait does it, and Middleware calls it), or the
	// burst goes straight through. Other limiters admit at once.
	Delay time.Duration
	// Reset is how long until the key's full limit is available again
	// (the RateLimit-Reset header). Zero means the quota is already full.
	Reset time.Duration
}

// Limiter decides whether one more request for key is allowed now.
// Implementations must be safe for concurrent use.
type Limiter interface {
	Allow(key string) Decision
}

// keyed is a tiny helper: a mutex-guarded map of per-key state. One mutex
// for all keys is simple and fast enough for a lesson; a high-traffic
// limiter would shard the map (or use Redis) to avoid contention.
//
// State is never evicted here, so the map grows with the number of distinct
// keys. Production limiters expire idle keys (a TTL, or Redis EXPIRE), as
// distributed.Store does.
type keyed[S any] struct {
	mu    sync.Mutex
	state map[string]*S
}

func (k *keyed[S]) get(key string) *S {
	if k.state == nil {
		k.state = map[string]*S{}
	}
	s, ok := k.state[key]
	if !ok {
		s = new(S)
		k.state[key] = s
	}
	return s
}

// atLeast clamps d to a minimum of min.
func atLeast(d, min time.Duration) time.Duration {
	if d < min {
		return min
	}
	return d
}
