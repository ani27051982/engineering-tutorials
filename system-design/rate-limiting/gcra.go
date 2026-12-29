// GCRA (generic cell rate algorithm) rate limiter: a token bucket stored as
// one timestamp per key, the form most Redis-backed limiters use.
//
// Author: Animesh Kumar Dubey

package ratelimit

import "time"

// GCRAPolicy is a rate plus a burst, expressed the way GCRA needs it.
//
// GCRA keeps one value per key: the theoretical arrival time (TAT), the
// moment the key would be "caught up" if every admitted request were spaced
// exactly Period apart. A request is admitted if, after adding its cost to
// the TAT, the key is no more than Burst periods ahead of now.
//
// It makes exactly the same decisions as TokenBucket with the same rate and
// capacity (a unit test proves it on random traffic, on a clock that only
// moves forward), but the state is a single timestamp: 8 bytes in a store,
// one time.Time (24 bytes) here. If the clock steps back, GCRA refuses until
// it has caught up, while the bucket still hands out the tokens it holds.
// The small state is why GCRA is the usual choice for a central store:
// one GET and one SET inside a Lua script (or the redis-cell CL.THROTTLE
// command), no refill bookkeeping, and an exact Retry-After for free.
type GCRAPolicy struct {
	Period time.Duration // time to earn one request: 1 / rate
	Burst  int           // how many requests may arrive at once
}

// NewGCRAPolicy builds a policy from a rate per second and a burst size.
func NewGCRAPolicy(ratePerSecond float64, burst int) GCRAPolicy {
	return GCRAPolicy{Period: perRequest(ratePerSecond, burst), Burst: burst}
}

// Step is the whole algorithm. Given the stored TAT (zero for a new key)
// and the current time it returns the decision and the TAT to store. On a
// rejection the returned TAT equals the old one, so rejected requests cost
// nothing (the same rule as the sliding log: retries must not extend a
// lockout). cost is usually 1; a lease of k tokens uses cost k. A cost above
// Burst never fits, however long the caller waits.
func (p GCRAPolicy) Step(tat, now time.Time, cost int) (time.Time, Decision) {
	tolerance := time.Duration(p.Burst) * p.Period
	if tat.Before(now) {
		tat = now // idle keys do not bank more than the burst
	}
	newTAT := tat.Add(time.Duration(cost) * p.Period)
	allowAt := newTAT.Add(-tolerance)
	if now.Before(allowAt) {
		// Not before allowAt: the exact moment this request would fit.
		return tat, Decision{Limit: p.Burst, RetryAfter: allowAt.Sub(now), Reset: tat.Sub(now)}
	}
	remaining := int((tolerance - newTAT.Sub(now)) / p.Period)
	return newTAT, Decision{Allowed: true, Limit: p.Burst, Remaining: remaining, Reset: newTAT.Sub(now)}
}

// GCRA is an in-process Limiter using GCRAPolicy per key.
type GCRA struct {
	policy GCRAPolicy
	clock  Clock
	keys   keyed[gcraState]
}

type gcraState struct{ tat time.Time }

// NewGCRA creates a GCRA limiter allowing ratePerSecond on average and up
// to burst requests at once.
func NewGCRA(burst int, ratePerSecond float64, clock Clock) *GCRA {
	return &GCRA{policy: NewGCRAPolicy(ratePerSecond, burst), clock: clock}
}

// Allow implements Limiter.
func (g *GCRA) Allow(key string) Decision {
	now := g.clock.Now()
	g.keys.mu.Lock()
	defer g.keys.mu.Unlock()
	s := g.keys.get(key)
	var d Decision
	s.tat, d = g.policy.Step(s.tat, now, 1)
	return d
}
