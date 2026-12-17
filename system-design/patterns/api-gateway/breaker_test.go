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
	for i := 0; i < 2; i++ {
		_ = b.Allow()
		b.Record(false)
	}
	_ = b.Allow()
	b.Record(true) // resets the run
	for i := 0; i < 3; i++ {
		if err := b.Allow(); err != nil {
			t.Fatalf("call %d refused while closed", i)
		}
		b.Record(false)
	}
	if b.State() != Open || !errors.Is(b.Allow(), ErrBreakerOpen) {
		t.Fatal("should be open after 3 failures in a row")
	}
	c.Advance(time.Second)
	if b.State() != HalfOpen {
		t.Fatal("should be half-open after OpenFor")
	}
	if b.Allow() != nil || !errors.Is(b.Allow(), ErrBreakerOpen) {
		t.Fatal("half-open admits exactly HalfOpenProbes calls")
	}
	b.Record(false)
	if b.State() != Open {
		t.Fatal("a failed probe reopens")
	}
	c.Advance(time.Second)
	_ = b.Allow()
	b.Record(true)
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
	for i := 0; i < 9; i++ {
		_ = b.Allow()
		b.Record(i%2 == 0)
	}
	if b.State() != Closed {
		t.Fatal("not enough calls yet")
	}
	_ = b.Allow()
	b.Record(false)
	if b.State() != Open {
		t.Fatal("5 of 10 failed: should be open")
	}
}

func TestBreakerCancelFreesProbe(t *testing.T) {
	c := NewManualClock(t0)
	b := NewBreaker(BreakerConfig{ConsecutiveFailures: 1, Window: 1, OpenFor: time.Second, HalfOpenProbes: 1}, c.Now)
	_ = b.Allow()
	b.Record(false)
	c.Advance(time.Second)
	_ = b.Allow()
	b.Cancel() // the client went away during the probe
	if b.Allow() != nil {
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
