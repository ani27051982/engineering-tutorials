// Unit tests for fixedwindow.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"testing"
	"time"
)

func TestFixedWindowLimitsPerWindow(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewFixedWindow(3, time.Minute, clk)
	if got := allowN(l, "k", 5); got != 3 {
		t.Fatalf("allowed %d, want 3", got)
	}
	clk.Advance(20 * time.Second)
	d := l.Allow("k")
	expectAllowed(t, d, false)
	if d.RetryAfter != 40*time.Second {
		t.Fatalf("RetryAfter = %v, want 40s (to the window end)", d.RetryAfter)
	}
	clk.Advance(40 * time.Second)
	if got := allowN(l, "k", 5); got != 3 {
		t.Fatalf("new window allowed %d", got)
	}
}

func TestFixedWindowRemainingCountsDown(t *testing.T) {
	l := NewFixedWindow(3, time.Second, NewFakeClock(t0))
	for want := 2; want >= 0; want-- {
		if d := l.Allow("k"); d.Remaining != want || d.Limit != 3 {
			t.Fatalf("got %+v, want remaining %d", d, want)
		}
	}
}

func TestFixedWindowKeysAreIndependent(t *testing.T) {
	l := NewFixedWindow(1, time.Minute, NewFakeClock(t0))
	expectAllowed(t, l.Allow("alice"), true)
	expectAllowed(t, l.Allow("alice"), false)
	expectAllowed(t, l.Allow("bob"), true)
}

func TestFixedWindowAllowsBurstAtBoundary(t *testing.T) {
	// This is the algorithm's documented weakness, pinned so nobody is
	// surprised: 2x the limit inside two seconds around a boundary.
	clk := NewFakeClock(t0.Add(59 * time.Second))
	l := NewFixedWindow(10, time.Minute, clk)
	n := allowN(l, "k", 10)
	clk.Advance(time.Second)
	n += allowN(l, "k", 10)
	if n != 20 {
		t.Fatalf("allowed %d", n)
	}
}
