// Unit tests for Decision.Reset (the RateLimit-Reset value) in every limiter.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"testing"
	"time"
)

func TestResetTellsWhenTheFullLimitIsBack(t *testing.T) {
	clk := NewFakeClock(t0.Add(200 * time.Millisecond))
	cases := []struct {
		name string
		l    Limiter
		want time.Duration // Reset after one request
	}{
		{"fixed window: until the window ends", NewFixedWindow(3, time.Second, clk), 800 * time.Millisecond},
		{"sliding log: until this request slides out", NewSlidingWindowLog(3, time.Second, clk), time.Second},
		{"sliding counter: until the next window ends", NewSlidingWindowCounter(3, time.Second, clk), 1800 * time.Millisecond},
		{"token bucket: until one token is earned back", NewTokenBucket(3, 2, clk), 500 * time.Millisecond},
		{"leaky bucket: until the queue drains", NewLeakyBucket(3, 2, clk), 500 * time.Millisecond},
		{"gcra: same as the token bucket", NewGCRA(3, 2, clk), 500 * time.Millisecond},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if d := c.l.Allow("k"); d.Reset != c.want {
				t.Fatalf("Reset = %v, want %v", d.Reset, c.want)
			}
		})
	}
}

func TestResetSecondsRoundsUpAndKeepsZero(t *testing.T) {
	cases := map[time.Duration]int{0: 0, -time.Second: 0, time.Millisecond: 1, time.Second: 1, 1500 * time.Millisecond: 2}
	for in, want := range cases {
		if got := ResetSeconds(in); got != want {
			t.Fatalf("ResetSeconds(%v) = %d, want %d", in, got, want)
		}
	}
}
