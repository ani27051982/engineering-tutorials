// Backoff policies: how long to wait before retry number n.
//
// Seven policies, from the naive to the ones AWS, gRPC and Google SRE
// recommend: immediate, fixed, exponential, capped exponential, full jitter,
// equal jitter and decorrelated jitter (Marc Brooker, "Exponential Backoff
// And Jitter", AWS Architecture Blog, 2015). Jitter takes its randomness from an
// injected source so tests and simulations are deterministic.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"math"
	"math/rand/v2"
	"sync"
	"time"
)

// Rand is the randomness a jittered backoff needs. *rand.Rand from
// math/rand/v2 satisfies it.
type Rand interface {
	Int64N(n int64) int64
}

// LockedRand makes a Rand safe for concurrent use (a Policy shared by many
// goroutines draws jitter from one source).
type LockedRand struct {
	mu sync.Mutex
	r  Rand
}

// NewLockedRand wraps r.
func NewLockedRand(r Rand) *LockedRand { return &LockedRand{r: r} }

// Int64N implements Rand.
func (l *LockedRand) Int64N(n int64) int64 {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.r.Int64N(n)
}

// Backoff computes the delay before retry n (1 for the first retry). prev is
// the delay used before the previous retry (0 before the first); only
// decorrelated jitter uses it. rng may be nil for policies without jitter.
type Backoff interface {
	Delay(n int, prev time.Duration, rng Rand) time.Duration
	Name() string
}

// maxDelay keeps exponential growth from overflowing time.Duration.
const maxDelay = time.Duration(math.MaxInt64 / 4)

// expo returns min(cap, base * mult^(n-1)) without overflow. cap <= 0 means
// no cap (maxDelay); a cap above maxDelay, such as math.MaxInt64, too.
func expo(base time.Duration, mult float64, n int, cap time.Duration) time.Duration {
	if cap <= 0 || cap > maxDelay {
		cap = maxDelay
	}
	if n < 1 || base <= 0 {
		return 0
	}
	if mult < 1 {
		mult = 1
	}
	d := float64(base) * math.Pow(mult, float64(n-1))
	if d >= float64(cap) || math.IsInf(d, 1) || math.IsNaN(d) {
		return cap
	}
	return time.Duration(d)
}

// uniform draws a duration in [lo, hi] (inclusive).
func uniform(lo, hi time.Duration, rng Rand) time.Duration {
	if hi <= lo {
		return lo
	}
	if rng == nil {
		panic("retry: a jittered backoff needs a Rand")
	}
	return lo + time.Duration(rng.Int64N(int64(hi-lo)+1))
}

// Immediate retries with no wait at all. It is here to show why not.
type Immediate struct{}

func (Immediate) Delay(int, time.Duration, Rand) time.Duration { return 0 }
func (Immediate) Name() string                                 { return "immediate" }

// Fixed waits the same time before every retry.
type Fixed struct{ D time.Duration }

func (f Fixed) Delay(n int, _ time.Duration, _ Rand) time.Duration {
	if n < 1 {
		return 0
	}
	return f.D
}
func (Fixed) Name() string { return "fixed" }

// Exponential waits Base * Multiplier^(n-1) with no cap (Multiplier 0 means 2).
// After ten retries a 100 ms base is already 51 s: always cap it.
type Exponential struct {
	Base       time.Duration
	Multiplier float64
}

func (e Exponential) Delay(n int, _ time.Duration, _ Rand) time.Duration {
	m := e.Multiplier
	if m == 0 {
		m = 2
	}
	return expo(e.Base, m, n, 0)
}
func (Exponential) Name() string { return "exponential" }

// Capped waits min(Cap, Base * 2^(n-1)): exponential with a ceiling, but
// every client that failed at the same moment still retries at the same
// moment.
type Capped struct{ Base, Cap time.Duration }

func (c Capped) Delay(n int, _ time.Duration, _ Rand) time.Duration {
	return expo(c.Base, 2, n, c.Cap)
}
func (Capped) Name() string { return "capped" }

// FullJitter waits a uniform draw in [0, min(Cap, Base * 2^(n-1))]. It
// spreads a crowd the most and does the least total work in Brooker's
// simulations; its mean wait is half of the capped one.
type FullJitter struct{ Base, Cap time.Duration }

func (f FullJitter) Delay(n int, _ time.Duration, rng Rand) time.Duration {
	if n < 1 {
		return 0
	}
	return uniform(0, expo(f.Base, 2, n, f.Cap), rng)
}
func (FullJitter) Name() string { return "full-jitter" }

// EqualJitter waits half the capped delay plus a uniform draw over the
// other half: never shorter than half the ceiling, so it keeps some
// guaranteed back-off at the price of less spreading.
type EqualJitter struct{ Base, Cap time.Duration }

func (e EqualJitter) Delay(n int, _ time.Duration, rng Rand) time.Duration {
	if n < 1 {
		return 0
	}
	c := expo(e.Base, 2, n, e.Cap)
	return c/2 + uniform(0, c-c/2, rng)
}
func (EqualJitter) Name() string { return "equal-jitter" }

// DecorrelatedJitter waits min(Cap, uniform(Base, 3 * prev)), with prev =
// Base before the first retry. Each delay depends on the previous one, not
// on n, so the delays of two clients drift apart quickly.
type DecorrelatedJitter struct{ Base, Cap time.Duration }

func (d DecorrelatedJitter) Delay(n int, prev time.Duration, rng Rand) time.Duration {
	if n < 1 {
		return 0
	}
	if prev < d.Base {
		prev = d.Base
	}
	hi := prev * 3
	if hi/3 != prev || hi < 0 { // overflow
		hi = maxDelay
	}
	v := uniform(d.Base, hi, rng)
	if d.Cap > 0 && v > d.Cap {
		v = d.Cap
	}
	return v
}
func (DecorrelatedJitter) Name() string { return "decorrelated-jitter" }

// BackoffByName builds a policy from its Name with the given base and cap,
// for command-line flags and the /call endpoint.
func BackoffByName(name string, base, cap time.Duration) (Backoff, bool) {
	switch name {
	case "immediate", "none":
		return Immediate{}, true
	case "fixed":
		return Fixed{D: base}, true
	case "exponential":
		return Exponential{Base: base}, true
	case "capped":
		return Capped{Base: base, Cap: cap}, true
	case "full-jitter":
		return FullJitter{Base: base, Cap: cap}, true
	case "equal-jitter":
		return EqualJitter{Base: base, Cap: cap}, true
	case "decorrelated-jitter", "decorrelated":
		return DecorrelatedJitter{Base: base, Cap: cap}, true
	}
	return nil, false
}

// NewRand returns a seeded generator, so every jittered run can be repeated.
func NewRand(seed uint64) *rand.Rand { return newPCG(seed, seed^0x9e3779b97f4a7c15) }

func newPCG(a, b uint64) *rand.Rand { return rand.New(rand.NewPCG(a, b)) }
