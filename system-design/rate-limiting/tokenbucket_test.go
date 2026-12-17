// Unit tests for tokenbucket.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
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
