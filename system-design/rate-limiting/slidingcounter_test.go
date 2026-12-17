// Unit tests for slidingcounter.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"testing"
	"time"
)

func TestSlidingCounterWeightsPreviousWindow(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewSlidingWindowCounter(10, time.Minute, clk)
	if got := allowN(l, "k", 10); got != 10 {
		t.Fatalf("first window allowed %d", got)
	}
	// 15 s into the next window, 75% of the previous window still counts:
	// estimate = 10*0.75 + current, so only 2 more fit (7.5+2 = 9.5 <= 10).
	clk.Advance(75 * time.Second)
	if got := allowN(l, "k", 10); got != 2 {
		t.Fatalf("allowed %d, want 2", got)
	}
}

func TestSlidingCounterBlocksMostOfTheBoundaryBurst(t *testing.T) {
	clk := NewFakeClock(t0.Add(59 * time.Second))
	l := NewSlidingWindowCounter(10, time.Minute, clk)
	n := allowN(l, "k", 10)
	clk.Advance(time.Second)
	n += allowN(l, "k", 10)
	// Fixed window would allow 20 here.
	if n > 11 {
		t.Fatalf("allowed %d across the boundary", n)
	}
}

func TestSlidingCounterRetryAfterIsWhenASlotOpens(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewSlidingWindowCounter(4, 10*time.Second, clk)
	allowN(l, "k", 4)
	clk.Advance(10 * time.Second) // new window, previous = 4, weight 1
	d := l.Allow("k")
	expectAllowed(t, d, false)
	// Need 4*(1 - t/10s) + 0 + 1 <= 4  =>  t >= 2.5 s
	if d.RetryAfter != 2500*time.Millisecond {
		t.Fatalf("RetryAfter = %v", d.RetryAfter)
	}
	clk.Advance(d.RetryAfter)
	expectAllowed(t, l.Allow("k"), true)
}

func TestSlidingCounterForgetsAfterTwoIdleWindows(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewSlidingWindowCounter(3, time.Second, clk)
	allowN(l, "k", 3)
	clk.Advance(2 * time.Second)
	if got := allowN(l, "k", 3); got != 3 {
		t.Fatalf("allowed %d after idling", got)
	}
}

func TestSlidingCounterRetryAfterWhenCurrentWindowIsFull(t *testing.T) {
	clk := NewFakeClock(t0.Add(100 * time.Millisecond))
	l := NewSlidingWindowCounter(3, time.Second, clk)
	allowN(l, "k", 3)
	d := l.Allow("k")
	// 900 ms until the window ends, then 3*(1-t/1s)+1 <= 3 needs t >= 1/3 s.
	if want := 900*time.Millisecond + 333333334*time.Nanosecond; d.RetryAfter != want {
		t.Fatalf("RetryAfter = %v, want %v", d.RetryAfter, want)
	}
	clk.Advance(d.RetryAfter - time.Nanosecond)
	expectAllowed(t, l.Allow("k"), false)
	clk.Advance(time.Nanosecond)
	expectAllowed(t, l.Allow("k"), true)
}
