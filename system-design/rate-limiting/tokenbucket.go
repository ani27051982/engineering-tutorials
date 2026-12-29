// Token-bucket rate limiter allowing bursts up to capacity and a steady refill
// rate, tracking credit lazily in integer nanoseconds.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"fmt"
	"math"
	"time"
)

// TokenBucket holds up to Capacity tokens per key and refills at Rate
// tokens per second. Each request spends one token.
//
// When to pick it: you want a sustained rate but also want to allow short
// bursts (an app that fires 10 calls on startup, then idles). Capacity is
// the burst size, Rate the long-run average. Used by AWS API Gateway,
// Stripe and Go's golang.org/x/time/rate.
//
// Tokens are refilled lazily on each call from the elapsed time, so there
// is no background goroutine per key. The balance is kept as integer
// nanoseconds of credit (one token = one refill interval) rather than a
// float64 token count: repeated float additions drift, and a request
// arriving exactly when its token is due would be rejected by 1e-16.
type TokenBucket struct {
	capacity int
	interval time.Duration // time to earn one token
	clock    Clock
	keys     keyed[bucketState]
}

type bucketState struct {
	credit time.Duration // tokens * interval, in [0, capacity*interval]
	last   time.Time
	init   bool
}

// NewTokenBucket creates a token-bucket limiter refilling ratePerSecond
// tokens per second. A new key starts full.
func NewTokenBucket(capacity int, ratePerSecond float64, clock Clock) *TokenBucket {
	return &TokenBucket{capacity: capacity, interval: perRequest(ratePerSecond, capacity), clock: clock}
}

// perRequest converts a rate into the time one request "costs". It panics if
// that time, or a whole bucket of capacity requests, does not fit in a
// time.Duration (1 ns to 292 years): a rate of 0 would become a negative
// time, and a limiter built on it would let everything through. To block a
// key, use capacity 0.
func perRequest(ratePerSecond float64, capacity int) time.Duration {
	ns := float64(time.Second) / ratePerSecond
	// Written so that NaN fails too. The factor keeps clear of the largest int64.
	if !(ns >= 1 && ns*float64(max(capacity, 1)) < math.MaxInt64/2) {
		panic(fmt.Sprintf("ratelimit: rate %v per second with capacity %d is out of range", ratePerSecond, capacity))
	}
	return time.Duration(ns)
}

// Allow implements Limiter.
func (b *TokenBucket) Allow(key string) Decision {
	now := b.clock.Now()
	full := time.Duration(b.capacity) * b.interval
	b.keys.mu.Lock()
	defer b.keys.mu.Unlock()
	s := b.keys.get(key)
	if !s.init {
		s.credit, s.last, s.init = full, now, true
	}
	// A clock that steps backwards (NTP correction) must not mint tokens
	// from a negative elapsed time, nor move `last` back.
	if elapsed := now.Sub(s.last); elapsed > 0 {
		// Cap at capacity: idling for an hour does not earn an hour of burst.
		s.credit = min(full, s.credit+elapsed)
		s.last = now
	}
	if s.credit < b.interval {
		return Decision{Limit: b.capacity, RetryAfter: b.interval - s.credit, Reset: full - s.credit}
	}
	s.credit -= b.interval
	return Decision{Allowed: true, Limit: b.capacity, Remaining: int(s.credit / b.interval), Reset: full - s.credit}
}
