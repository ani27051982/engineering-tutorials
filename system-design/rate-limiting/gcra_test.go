// Unit tests for gcra.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"math/rand"
	"testing"
	"time"
)

func TestGCRAAllowsBurstThenPacesAtTheRate(t *testing.T) {
	clk := NewFakeClock(t0)
	g := NewGCRA(5, 10, clk) // burst 5, one request every 100 ms
	if got := allowN(g, "k", 8); got != 5 {
		t.Fatalf("burst allowed %d, want 5", got)
	}
	d := g.Allow("k")
	if d.Allowed || d.RetryAfter != 100*time.Millisecond {
		t.Fatalf("want a rejection with RetryAfter 100ms, got %+v", d)
	}
	clk.Advance(d.RetryAfter)
	if !g.Allow("k").Allowed {
		t.Fatal("rejected after waiting exactly RetryAfter")
	}
}

// GCRA is a token bucket in disguise: on the same random traffic both make
// identical decisions, with identical Remaining, RetryAfter and Reset.
func TestGCRAMatchesTokenBucketExactly(t *testing.T) {
	rng := rand.New(rand.NewSource(42))
	clk := NewFakeClock(t0)
	g, b := NewGCRA(7, 3, clk), NewTokenBucket(7, 3, clk)
	for i := 0; i < 5000; i++ {
		clk.Advance(time.Duration(rng.Int63n(int64(700 * time.Millisecond))))
		key := []string{"a", "b"}[rng.Intn(2)]
		dg, db := g.Allow(key), b.Allow(key)
		if dg != db {
			t.Fatalf("step %d: GCRA %+v, token bucket %+v", i, dg, db)
		}
	}
}

func TestGCRAPolicyStepRejectionStoresNothing(t *testing.T) {
	p := NewGCRAPolicy(1, 1)
	tat, d := p.Step(time.Time{}, t0, 1)
	if !d.Allowed {
		t.Fatal("first request rejected")
	}
	tat2, d := p.Step(tat, t0, 1)
	if d.Allowed || !tat2.Equal(tat) {
		t.Fatalf("a rejection moved the TAT: %v -> %v", tat, tat2)
	}
	if d.RetryAfter != time.Second || d.Reset != time.Second {
		t.Fatalf("RetryAfter %v Reset %v, want 1s and 1s", d.RetryAfter, d.Reset)
	}
}

func TestGCRAClockStepBackDoesNotMint(t *testing.T) {
	clk := NewFakeClock(t0)
	g := NewGCRA(2, 1, clk)
	allowN(g, "k", 2)
	clk.Advance(-10 * time.Second)
	if g.Allow("k").Allowed {
		t.Fatal("allowed after the clock went back")
	}
}
