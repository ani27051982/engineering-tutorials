// Unit tests for clock.go in the distributed-cache package.
//
// Author: Animesh Kumar Dubey

package dcache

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

func TestCounterOnlyGoesUp(t *testing.T) {
	c := NewCounter(41)
	if a, b := c.Next(), c.Next(); a != 42 || b != 43 {
		t.Fatalf("got %d, %d", a, b)
	}
}
