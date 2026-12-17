// Unit tests for slidinglog.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"testing"
	"time"
)

func TestSlidingLogIsExactAcrossBoundaries(t *testing.T) {
	clk := NewFakeClock(t0.Add(59 * time.Second))
	l := NewSlidingWindowLog(10, time.Minute, clk)
	n := allowN(l, "k", 10)
	clk.Advance(time.Second)
	n += allowN(l, "k", 10)
	if n != 10 {
		t.Fatalf("allowed %d across the boundary, want exactly 10", n)
	}
}

func TestSlidingLogFreesSlotsAsEntriesExpire(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewSlidingWindowLog(2, 10*time.Second, clk)
	l.Allow("k") // t=0
	clk.Advance(4 * time.Second)
	l.Allow("k") // t=4
	d := l.Allow("k")
	expectAllowed(t, d, false)
	if d.RetryAfter != 6*time.Second {
		t.Fatalf("RetryAfter = %v, want 6s", d.RetryAfter)
	}
	clk.Advance(6 * time.Second) // t=10: the t=0 entry is exactly window old
	expectAllowed(t, l.Allow("k"), true)
	expectAllowed(t, l.Allow("k"), false)
}

func TestSlidingLogKeysAreIndependent(t *testing.T) {
	l := NewSlidingWindowLog(1, time.Minute, NewFakeClock(t0))
	expectAllowed(t, l.Allow("a"), true)
	expectAllowed(t, l.Allow("b"), true)
	expectAllowed(t, l.Allow("a"), false)
}
