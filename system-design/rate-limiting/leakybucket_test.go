// Unit tests for leakybucket.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"testing"
	"time"
)

func TestLeakyBucketQueuesThenRejects(t *testing.T) {
	l := NewLeakyBucket(3, 1, NewFakeClock(t0))
	delays := []time.Duration{}
	for i := 0; i < 3; i++ {
		d := l.Allow("k")
		expectAllowed(t, d, true)
		delays = append(delays, d.Delay)
	}
	// Admitted requests leave one per second: a smooth output rate.
	want := []time.Duration{0, time.Second, 2 * time.Second}
	for i := range want {
		if delays[i] != want[i] {
			t.Fatalf("delays %v want %v", delays, want)
		}
	}
	d := l.Allow("k")
	expectAllowed(t, d, false)
	if d.RetryAfter != time.Second {
		t.Fatalf("RetryAfter = %v", d.RetryAfter)
	}
}

func TestLeakyBucketDrainsOverTime(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewLeakyBucket(2, 10, clk) // drains 10/s
	allowN(l, "k", 2)
	expectAllowed(t, l.Allow("k"), false)
	clk.Advance(100 * time.Millisecond) // one request drained
	d := l.Allow("k")
	expectAllowed(t, d, true)
	if d.Delay != 100*time.Millisecond {
		t.Fatalf("Delay = %v", d.Delay)
	}
}

func TestLeakyBucketKeysAreIndependent(t *testing.T) {
	l := NewLeakyBucket(1, 1, NewFakeClock(t0))
	expectAllowed(t, l.Allow("a"), true)
	expectAllowed(t, l.Allow("a"), false)
	expectAllowed(t, l.Allow("b"), true)
}
