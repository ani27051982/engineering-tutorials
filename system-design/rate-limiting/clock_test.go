// Unit tests for the rate-limiting package: clock.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"testing"
	"time"
)

func TestFakeClockAdvances(t *testing.T) {
	c := NewFakeClock(t0)
	c.Advance(1500 * time.Millisecond)
	if got := c.Now().Sub(t0); got != 1500*time.Millisecond {
		t.Fatalf("advanced %v", got)
	}
}

func TestSystemClockMoves(t *testing.T) {
	if (SystemClock{}).Now().IsZero() {
		t.Fatal("zero time")
	}
}
