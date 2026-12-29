// Unit tests for breaker.go: the state machine on a manual clock and the
// bulkhead.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"errors"
	"strings"
	"testing"
	"time"
)

func TestBreakerConsecutiveFailures(t *testing.T) {
	c := NewManualClock(t0)
	b := NewBreaker(BreakerConfig{ConsecutiveFailures: 3, Window: 10, MinCalls: 10, FailureRatio: 0.9, OpenFor: time.Second, HalfOpenProbes: 1}, c.Now)
	call := func(success bool) error {
		generation, err := b.Allow()
		if err == nil {
			b.Record(generation, success)
		}
		return err
	}
	for i := 0; i < 2; i++ {
		_ = call(false)
	}
	_ = call(true) // resets the run
	for i := 0; i < 3; i++ {
		if err := call(false); err != nil {
			t.Fatalf("call %d refused while closed", i)
		}
	}
	if b.State() != Open || !errors.Is(call(true), ErrBreakerOpen) {
		t.Fatal("should be open after 3 failures in a row")
	}
	c.Advance(time.Second)
	if b.State() != HalfOpen {
		t.Fatal("should be half-open after OpenFor")
	}
	probe, err := b.Allow()
	if err != nil || !errors.Is(call(true), ErrBreakerOpen) {
		t.Fatal("half-open admits exactly HalfOpenProbes calls")
	}
	b.Record(probe, false)
	if b.State() != Open {
		t.Fatal("a failed probe reopens")
	}
	c.Advance(time.Second)
	_ = call(true)
	if b.State() != Closed {
		t.Fatal("a good probe closes")
	}
	var reasons []string
	for _, tr := range b.Transitions() {
		reasons = append(reasons, tr.From.String()+">"+tr.To.String())
	}
	want := "closed>open open>half-open half-open>open open>half-open half-open>closed"
	if got := strings.Join(reasons, " "); got != want {
		t.Fatalf("transitions %q, want %q", got, want)
	}
}

func TestBreakerFailureRatio(t *testing.T) {
	b := NewBreaker(BreakerConfig{ConsecutiveFailures: 0, Window: 10, MinCalls: 10, FailureRatio: 0.5, OpenFor: time.Second}, NewManualClock(t0).Now)
	// Alternate success and failure: never 2 in a row, but 50% overall.
	call := func(success bool) {
		generation, _ := b.Allow()
		b.Record(generation, success)
	}
	for i := 0; i < 9; i++ {
		call(i%2 == 0)
	}
	if b.State() != Closed {
		t.Fatal("not enough calls yet")
	}
	call(false)
	if b.State() != Open {
		t.Fatal("5 of 10 failed: should be open")
	}
}

func TestBreakerCancelFreesProbe(t *testing.T) {
	c := NewManualClock(t0)
	b := NewBreaker(BreakerConfig{ConsecutiveFailures: 1, Window: 1, OpenFor: time.Second, HalfOpenProbes: 1}, c.Now)
	generation, _ := b.Allow()
	b.Record(generation, false)
	c.Advance(time.Second)
	generation, _ = b.Allow()
	b.Cancel(generation) // the client went away during the probe
	if _, err := b.Allow(); err != nil {
		t.Fatal("a cancelled probe must free its slot")
	}
}

func TestBulkhead(t *testing.T) {
	b := NewBulkhead(2)
	if !b.TryAcquire() || !b.TryAcquire() || b.TryAcquire() {
		t.Fatal("cap is 2")
	}
	b.Release()
	if !b.TryAcquire() || b.Denied() != 1 || b.InUse() != 2 {
		t.Fatalf("in use %d denied %d", b.InUse(), b.Denied())
	}
	if !NewBulkhead(0).TryAcquire() {
		t.Fatal("0 means unlimited")
	}
}

// A slow call that began before the breaker opened is not a probe: when it
// ends in half-open, its result says nothing about the upstream now.
func TestBreakerIgnoresCallsFromBeforeTheTrip(t *testing.T) {
	for _, slowCallSucceeds := range []bool{true, false} {
		c := NewManualClock(t0)
		b := NewBreaker(BreakerConfig{ConsecutiveFailures: 3, Window: 10, OpenFor: 5 * time.Second, HalfOpenProbes: 2}, c.Now)
		slow, _ := b.Allow() // still running while the others fail
		cancelled, _ := b.Allow()
		for i := 0; i < 3; i++ {
			generation, _ := b.Allow()
			b.Record(generation, false)
		}
		c.Advance(5 * time.Second)
		first, err := b.Allow()
		if err != nil {
			t.Fatal(err)
		}
		b.Record(first, true)
		b.Record(slow, slowCallSucceeds)
		if b.State() != HalfOpen {
			t.Fatalf("one of two probes answered, then an old call ended (ok=%v): %v, want half-open", slowCallSucceeds, b.State())
		}
		second, err := b.Allow()
		if err != nil {
			t.Fatal(err)
		}
		b.Cancel(cancelled)
		if _, err := b.Allow(); err == nil {
			t.Fatal("cancelling an old call must not free the slot of a running probe")
		}
		b.Record(second, true)
		if b.State() != Closed {
			t.Fatalf("two good probes: %v", b.State())
		}
	}
}

func TestBreakerKeepsABoundedHistory(t *testing.T) {
	c := NewManualClock(t0)
	b := NewBreaker(BreakerConfig{ConsecutiveFailures: 1, Window: 1, OpenFor: time.Second, HalfOpenProbes: 1}, c.Now)
	for i := 0; i < 500; i++ { // an upstream that stays down
		generation, err := b.Allow()
		if err != nil {
			t.Fatal(err)
		}
		b.Record(generation, false)
		c.Advance(time.Second)
	}
	h := b.Transitions()
	if len(h) != maxTransitions || h[len(h)-1].To != Open || !h[len(h)-1].At.Equal(t0.Add(499*time.Second)) {
		t.Fatalf("%d transitions, last %+v", len(h), h[len(h)-1])
	}
}
