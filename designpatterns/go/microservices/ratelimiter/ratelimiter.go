// Package ratelimiter shows the Rate Limiter pattern at the edge of a
// service: one token bucket per API key. A bucket holds Capacity tokens and
// refills at RefillPerSecond tokens per second; a request takes one token,
// and without one it is rejected with RetryAfter, the value behind an HTTP
// 429 + Retry-After answer.
//
// Integer maths only: buckets count milli-tokens (1 token = 1000), so
// refilling r tokens per second is exactly r milli-tokens per millisecond,
// with no division and no fraction thrown away between requests. The clock
// is injected. Behaviour matches fixtures/regression/ratelimiter.json.
//
// Author: Animesh Kumar Dubey
package ratelimiter

import (
	"errors"
	"fmt"
	"math"
	"sync"
	"time"
)

const milliPerToken = 1000

// MaxLimit is the largest capacity or refill rate whose milli-tokens still fit
// in an int64.
const MaxLimit = math.MaxInt64 / milliPerToken

// Sentinel errors.
var (
	// ErrInvalidLimits is returned for a capacity or refill rate below 1 or
	// above MaxLimit.
	ErrInvalidLimits = errors.New("ratelimiter: capacity and refill rate must be from 1 to MaxLimit")
	// ErrEmptyKey is returned for an empty API key.
	ErrEmptyKey = errors.New("ratelimiter: empty api key")
)

// Decision is the answer to one request.
type Decision struct {
	// Allowed reports whether the request may proceed.
	Allowed bool
	// RetryAfter is 0 when allowed; otherwise the wait until one token is
	// there, rounded up to the millisecond so waiting exactly this long works.
	RetryAfter time.Duration
	// Remaining is the number of whole tokens left (0 when rejected).
	Remaining int64
}

type limits struct{ capacity, refillPerSecond int64 }

func validLimits(capacity, refillPerSecond int64) bool {
	return min(capacity, refillPerSecond) >= 1 && max(capacity, refillPerSecond) <= MaxLimit
}

type bucket struct {
	milliTokens int64
	lastRefill  time.Time
}

// Limiter holds per-key buckets with optional per-key limits. Buckets are
// created full on a key's first request. It is safe for concurrent use.
type Limiter struct {
	now      func() time.Time
	defaults limits

	mu        sync.Mutex
	overrides map[string]limits
	buckets   map[string]*bucket
}

// New returns a limiter whose default bucket holds capacity tokens and
// refills refillPerSecond tokens per second. now is the clock.
func New(capacity, refillPerSecond int64, now func() time.Time) (*Limiter, error) {
	if !validLimits(capacity, refillPerSecond) || now == nil {
		return nil, fmt.Errorf("%w: capacity=%d refill=%d", ErrInvalidLimits, capacity, refillPerSecond)
	}
	return &Limiter{now: now, defaults: limits{capacity, refillPerSecond},
		overrides: map[string]limits{}, buckets: map[string]*bucket{}}, nil
}

// LimitsFor returns the capacity and refill rate that apply to key.
func (l *Limiter) LimitsFor(key string) (capacity, refillPerSecond int64) {
	l.mu.Lock()
	defer l.mu.Unlock()
	lim := l.limitsFor(key)
	return lim.capacity, lim.refillPerSecond
}

func (l *Limiter) limitsFor(key string) limits {
	if o, ok := l.overrides[key]; ok {
		return o
	}
	return l.defaults
}

// TryAcquire takes one token from key's bucket if it has one.
func (l *Limiter) TryAcquire(key string) (Decision, error) {
	if key == "" {
		return Decision{}, ErrEmptyKey
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	b := l.refilled(key)
	if b.milliTokens >= milliPerToken {
		b.milliTokens -= milliPerToken
		return Decision{Allowed: true, Remaining: b.milliTokens / milliPerToken}, nil
	}
	rate := l.limitsFor(key).refillPerSecond
	deficit := milliPerToken - b.milliTokens
	// Round up: rounding down tells the client to come back 1 ms too early.
	waitMS := (deficit + rate - 1) / rate
	return Decision{RetryAfter: time.Duration(waitMS) * time.Millisecond}, nil
}

// SetOverride gives key its own limits from now on. An existing bucket is
// first refilled up to now at the old rate, then clamped to the new
// capacity: an override never hands out free tokens.
func (l *Limiter) SetOverride(key string, capacity, refillPerSecond int64) error {
	if key == "" {
		return ErrEmptyKey
	}
	if !validLimits(capacity, refillPerSecond) {
		return fmt.Errorf("%w: capacity=%d refill=%d", ErrInvalidLimits, capacity, refillPerSecond)
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	var b *bucket
	if _, ok := l.buckets[key]; ok {
		b = l.refilled(key)
	}
	l.overrides[key] = limits{capacity, refillPerSecond}
	if b != nil {
		b.milliTokens = min(b.milliTokens, capacity*milliPerToken)
	}
	return nil
}

// refilled returns key's bucket, created full or topped up to now.
// The caller holds l.mu.
func (l *Limiter) refilled(key string) *bucket {
	now := l.now()
	lim := l.limitsFor(key)
	capMilli := lim.capacity * milliPerToken
	b, ok := l.buckets[key]
	if !ok {
		b = &bucket{milliTokens: capMilli, lastRefill: now}
		l.buckets[key] = b
		return b
	}
	elapsed := now.Sub(b.lastRefill).Milliseconds()
	// A clock that jumps back must neither drain the bucket nor move
	// lastRefill back (that would refill the same interval twice later).
	if elapsed > 0 {
		needed := capMilli - b.milliTokens
		// Compare before multiplying so a long idle period cannot overflow.
		if elapsed > (needed-1)/lim.refillPerSecond {
			b.milliTokens = capMilli
		} else {
			b.milliTokens += elapsed * lim.refillPerSecond
		}
		// Move on by the milliseconds just counted, not to now: the rest of
		// the current millisecond belongs to the next refill.
		b.lastRefill = b.lastRefill.Add(time.Duration(elapsed) * time.Millisecond)
	}
	return b
}
