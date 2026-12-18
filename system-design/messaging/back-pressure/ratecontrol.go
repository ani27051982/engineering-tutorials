// Rate control: two ways to slow a producer down without coupling it to
// every message.
//
//   - AIMD (additive increase, multiplicative decrease) is TCP's congestion
//     control rule applied to a producer's send rate: every interval with
//     no congestion signal add a fixed step, on a signal multiply by a
//     factor (0.5). The signal can be a queue past a watermark (like ECN
//     marking), a rejection or a timeout. Many producers running AIMD
//     against one bottleneck converge to a fair share and keep the queue
//     short; one producer draws the familiar sawtooth.
//   - TokenBucket is a rate limit at the edge: past the rate, the request is
//     refused with 429 Too Many Requests and a Retry-After that says when a
//     token will be free. It protects the pipeline from any producer, but
//     only well-behaved clients (that wait Retry-After, with jitter) turn
//     the refusals into back-pressure; clients that retry at once turn
//     them into a retry storm (the rate_control example counts both).
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"math"
	"sort"
	"sync"
	"time"
)

// AIMD adjusts a rate. Not safe for concurrent use (one controller per producer).
type AIMD struct {
	Rate      float64 // current rate (units per second)
	Min, Max  float64
	Step      float64 // added per interval without congestion
	Factor    float64 // multiplied on congestion (0.5 in TCP Reno)
	Increases int
	Decreases int
}

// NewAIMD returns a controller starting at initial.
func NewAIMD(initial, min, max, step, factor float64) *AIMD {
	return &AIMD{Rate: initial, Min: min, Max: max, Step: step, Factor: factor}
}

// Update applies one interval's feedback and returns the new rate.
func (a *AIMD) Update(congested bool) float64 {
	if congested {
		a.Rate *= a.Factor
		a.Decreases++
	} else {
		a.Rate += a.Step
		a.Increases++
	}
	a.Rate = math.Max(a.Min, math.Min(a.Max, a.Rate))
	return a.Rate
}

// TokenBucket allows Rate events per second with bursts up to Burst.
// Not safe for concurrent use; TenantLimiter adds a lock.
type TokenBucket struct {
	Rate   float64
	Burst  float64
	tokens float64
	last   time.Time
	init   bool
}

// NewTokenBucket returns a full bucket.
func NewTokenBucket(rate, burst float64) *TokenBucket {
	return &TokenBucket{Rate: rate, Burst: burst, tokens: burst}
}

func (b *TokenBucket) refill(now time.Time) {
	if !b.init {
		b.last, b.init = now, true
		return
	}
	if dt := now.Sub(b.last).Seconds(); dt > 0 {
		b.tokens = math.Min(b.Burst, b.tokens+dt*b.Rate)
		b.last = now
	}
}

// Allow takes n tokens at now. When it refuses, retryAfter is how long
// until n tokens will be there; a request larger than Burst can never pass
// and gets retryAfter < 0.
func (b *TokenBucket) Allow(now time.Time, n float64) (ok bool, retryAfter time.Duration) {
	b.refill(now)
	if n > b.Burst {
		return false, -1
	}
	if b.tokens >= n {
		b.tokens -= n
		return true, 0
	}
	need := (n - b.tokens) / b.Rate
	return false, time.Duration(math.Ceil(need * float64(time.Second)))
}

// Tokens returns the tokens in the bucket at now.
func (b *TokenBucket) Tokens(now time.Time) float64 {
	b.refill(now)
	return b.tokens
}

// RetryAfterSeconds turns a wait into the integer seconds of an HTTP
// Retry-After header: rounded up, at least 1 (a 0 would invite an
// immediate retry).
func RetryAfterSeconds(d time.Duration) int {
	s := int(math.Ceil(d.Seconds()))
	if s < 1 {
		s = 1
	}
	return s
}

// TenantLimiter is one token bucket per tenant, so one noisy tenant runs
// out of its own tokens and not of everyone's. Safe for concurrent use.
type TenantLimiter struct {
	mu      sync.Mutex
	rate    float64
	burst   float64
	clock   Clock
	buckets map[string]*TokenBucket
	allowed map[string]uint64
	limited map[string]uint64
}

// NewTenantLimiter gives every tenant rate events per second, bursts of burst.
func NewTenantLimiter(rate, burst float64, clock Clock) *TenantLimiter {
	return &TenantLimiter{rate: rate, burst: burst, clock: clockOrReal(clock), buckets: map[string]*TokenBucket{},
		allowed: map[string]uint64{}, limited: map[string]uint64{}}
}

// Allow takes n tokens from tenant's bucket.
func (l *TenantLimiter) Allow(tenant string, n int) (bool, time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	b := l.buckets[tenant]
	if b == nil {
		b = NewTokenBucket(l.rate, l.burst)
		l.buckets[tenant] = b
	}
	ok, wait := b.Allow(l.clock.Now(), float64(n))
	if ok {
		l.allowed[tenant] += uint64(n)
	} else {
		l.limited[tenant] += uint64(n)
	}
	return ok, wait
}

// Burst is the largest request a tenant can ever make.
func (l *TenantLimiter) Burst() int { return int(l.burst) }

// TenantCounts is what the limiter did for one tenant.
type TenantCounts struct {
	Tenant  string `json:"tenant"`
	Allowed uint64 `json:"allowed"`
	Limited uint64 `json:"limited"`
}

// Counts returns per-tenant totals sorted by tenant.
func (l *TenantLimiter) Counts() []TenantCounts {
	l.mu.Lock()
	defer l.mu.Unlock()
	names := make([]string, 0, len(l.buckets))
	for t := range l.buckets {
		names = append(names, t)
	}
	sort.Strings(names)
	out := make([]TenantCounts, 0, len(names))
	for _, t := range names {
		out = append(out, TenantCounts{Tenant: t, Allowed: l.allowed[t], Limited: l.limited[t]})
	}
	return out
}
