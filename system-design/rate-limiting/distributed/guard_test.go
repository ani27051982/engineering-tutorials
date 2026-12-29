// Unit tests for breaker.go and guard.go: timeouts, the circuit breaker and
// the three fail modes.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

func TestBreakerOpensProbesAndCloses(t *testing.T) {
	b := NewBreaker(3, time.Second)
	for i := 0; i < 3; i++ {
		if !b.Allow(t0) {
			t.Fatal("closed breaker refused")
		}
		b.Failure(t0)
	}
	if b.State() != Open || b.Allow(t0.Add(999*time.Millisecond)) {
		t.Fatal("not open after 3 failures")
	}
	if !b.Allow(t0.Add(time.Second)) || b.State() != HalfOpen {
		t.Fatal("no probe after the cooldown")
	}
	if b.Allow(t0.Add(time.Second)) {
		t.Fatal("a second probe was let through while the first is in flight")
	}
	b.Failure(t0.Add(time.Second))
	if b.State() != Open || b.Opens() != 2 {
		t.Fatalf("failed probe: state %v opens %d", b.State(), b.Opens())
	}
	b.Allow(t0.Add(2 * time.Second))
	b.Success()
	if b.State() != Closed || !b.Allow(t0.Add(2*time.Second)) {
		t.Fatal("successful probe did not close the breaker")
	}
}

func gcraOp(key string) func(Backend) (ratelimit.Decision, error) {
	return func(b Backend) (ratelimit.Decision, error) {
		d, _, err := b.GCRA([]Cell{{Key: key, Policy: perSecond(1)}}, 1, nil)
		return d, err
	}
}

func TestFailModesWhenTheStoreIsDown(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	for mode, wantAllowed := range map[FailMode]bool{FailOpen: true, FailClosed: false, FailLocal: true} {
		g := &Guard{Backend: NewStore(clk), Net: downNet{}, Timeout: 5 * time.Millisecond, Mode: mode,
			Local: ratelimit.NewGCRA(1, 1, clk)}
		r := g.Do(t0, "k", gcraOp("k"))
		if r.Decision.Allowed != wantAllowed || !r.Degraded || r.Outcome != FromFallback || r.Latency != 5*time.Millisecond {
			t.Fatalf("%v: %+v", mode, r)
		}
		if mode == FailLocal {
			if g.Do(t0, "k", gcraOp("k")).Decision.Allowed {
				t.Fatal("fail-local did not limit: its local limiter has a burst of 1")
			}
		}
	}
}

// A reply that arrives after the timeout is a failure for the caller, but
// the script did run on the store: the slot is spent.
func TestTimedOutCallStillCountsOnTheStore(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := NewStore(clk)
	slow := &Guard{Backend: store, Net: fixedNet(20 * time.Millisecond), Timeout: 5 * time.Millisecond, Mode: FailClosed}
	if r := slow.Do(t0, "k", gcraOp("k")); r.Decision.Allowed || r.Outcome != FromFallback || slow.Stats.Timeouts.Load() != 1 {
		t.Fatalf("slow call: %+v", r)
	}
	fast := &Guard{Backend: store, Net: fixedNet(time.Millisecond), Timeout: 5 * time.Millisecond}
	if r := fast.Do(t0, "k", gcraOp("k")); r.Decision.Allowed {
		t.Fatal("the timed-out request's token was not spent")
	}
}

func TestBreakerShortCircuitsWithoutWaiting(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	g := &Guard{Backend: NewStore(clk), Net: downNet{}, Timeout: 50 * time.Millisecond,
		Breaker: NewBreaker(2, time.Second), Mode: FailOpen}
	g.Do(t0, "k", gcraOp("k"))
	g.Do(t0, "k", gcraOp("k"))
	r := g.Do(t0, "k", gcraOp("k"))
	if r.Outcome != ShortCircuit || r.Latency != 0 || !r.Decision.Allowed {
		t.Fatalf("open breaker: %+v", r)
	}
	if g.Stats.Calls.Load() != 2 || g.Stats.ShortCircuits.Load() != 1 || g.Stats.FailOpens.Load() != 3 {
		t.Fatalf("stats calls %d short %d failopen %d", g.Stats.Calls.Load(), g.Stats.ShortCircuits.Load(), g.Stats.FailOpens.Load())
	}
}

// A slow call that began before the breaker opened and answers afterwards
// says nothing about the store now: only a probe may close the breaker.
func TestLateSuccessDoesNotCloseAnOpenBreaker(t *testing.T) {
	b := NewBreaker(3, time.Second)
	for i := 0; i < 4; i++ { // four calls on their way
		b.Allow(t0)
	}
	for i := 0; i < 3; i++ {
		b.Failure(t0)
	}
	b.Success() // the fourth
	if b.State() != Open || b.Allow(t0.Add(500*time.Millisecond)) {
		t.Fatalf("state %v: closed without a cool-down or a probe", b.State())
	}
}
