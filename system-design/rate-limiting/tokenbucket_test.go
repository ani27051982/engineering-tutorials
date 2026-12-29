// Unit tests for tokenbucket.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"math"
	"testing"
	"time"
)

func TestTokenBucketAllowsBurstThenRate(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewTokenBucket(5, 2, clk) // burst 5, 2 req/s sustained
	if got := allowN(l, "k", 8); got != 5 {
		t.Fatalf("burst allowed %d, want 5", got)
	}
	d := l.Allow("k")
	if d.RetryAfter != 500*time.Millisecond {
		t.Fatalf("RetryAfter = %v, want 500ms (one token at 2/s)", d.RetryAfter)
	}
	clk.Advance(time.Second)
	if got := allowN(l, "k", 5); got != 2 {
		t.Fatalf("after 1s allowed %d, want 2", got)
	}
}

func TestTokenBucketRemaining(t *testing.T) {
	l := NewTokenBucket(3, 1, NewFakeClock(t0))
	if d := l.Allow("k"); d.Remaining != 2 || d.Limit != 3 {
		t.Fatalf("got %+v", d)
	}
}

func TestTokenBucketFractionalRefill(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewTokenBucket(1, 4, clk) // one token every 250 ms
	expectAllowed(t, l.Allow("k"), true)
	clk.Advance(200 * time.Millisecond)
	d := l.Allow("k")
	expectAllowed(t, d, false)
	if d.RetryAfter != 50*time.Millisecond {
		t.Fatalf("RetryAfter = %v, want 50ms", d.RetryAfter)
	}
	clk.Advance(50 * time.Millisecond)
	expectAllowed(t, l.Allow("k"), true)
}

// A rate of 0 used to become a negative time per token, so every request
// passed. Rates that cannot be represented are refused when the limiter is
// built, not at the first request.
func TestRatesThatCannotWorkAreRefusedAtConstruction(t *testing.T) {
	clk := NewFakeClock(t0)
	build := map[string]func(rate float64) Limiter{
		"token bucket": func(r float64) Limiter { return NewTokenBucket(5, r, clk) },
		"leaky bucket": func(r float64) Limiter { return NewLeakyBucket(5, r, clk) },
		"gcra":         func(r float64) Limiter { return NewGCRA(5, r, clk) },
	}
	for name, mk := range build {
		for _, rate := range []float64{0, -1, math.NaN(), 2e9, 1e-10} {
			func() {
				defer func() {
					if recover() == nil {
						t.Errorf("%s accepted a rate of %v per second", name, rate)
					}
				}()
				mk(rate)
			}()
		}
		if !mk(1.0 / 86400).Allow("k").Allowed { // once a day is fine
			t.Errorf("%s refused the first request at one per day", name)
		}
	}
}

// Limit 0 blocks a key in every algorithm. The sliding log and the sliding
// counter used to panic on it.
func TestLimitZeroBlocksInEveryAlgorithm(t *testing.T) {
	clk := NewFakeClock(t0)
	for name, l := range map[string]Limiter{
		"fixed window": NewFixedWindow(0, time.Second, clk), "sliding log": NewSlidingWindowLog(0, time.Second, clk),
		"sliding counter": NewSlidingWindowCounter(0, time.Second, clk), "token bucket": NewTokenBucket(0, 1, clk),
		"leaky bucket": NewLeakyBucket(0, 1, clk), "gcra": NewGCRA(0, 1, clk),
	} {
		if d := l.Allow("k"); d.Allowed || d.RetryAfter != time.Second {
			t.Errorf("%s with limit 0: %+v", name, d)
		}
	}
}
