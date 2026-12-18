// Unit tests for client-side adaptive throttling, the retry budget and
// readiness. All run on a manual clock with fixed seeds.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"math"
	"testing"
	"time"
)

func TestRejectProbabilityFormula(t *testing.T) {
	cases := []struct{ req, acc, want float64 }{
		{0, 0, 0},
		{100, 100, 0}, // healthy: nothing rejected locally
		{100, 50, 0},  // K = 2: up to 2x the accepts still pass
		{100, 25, 50.0 / 101},
		{100, 0, 100.0 / 101},
	}
	for _, c := range cases {
		if got := rejectProbability(c.req, c.acc, 2); math.Abs(got-c.want) > 1e-12 {
			t.Errorf("p(%v, %v) = %v, want %v", c.req, c.acc, got, c.want)
		}
	}
}

func TestThrottleLetsEverythingThroughWhileHealthy(t *testing.T) {
	clock := NewManualClock(Epoch)
	th := NewThrottle(2, 10*time.Second, 10, clock, 1)
	for i := 0; i < 1000; i++ {
		if !th.Allow() {
			t.Fatalf("request %d throttled against a healthy backend", i)
		}
		th.Done(true)
		clock.Advance(10 * time.Millisecond)
	}
	if th.Probability() != 0 {
		t.Fatalf("p = %v", th.Probability())
	}
}

func TestThrottleConvergesToTwiceTheAccepts(t *testing.T) {
	clock := NewManualClock(Epoch)
	th := NewThrottle(2, 10*time.Second, 10, clock, 7)
	sent := 0
	// The backend accepts 10 requests per second and refuses the rest; the
	// client wants 100 per second for 30 s.
	acceptedThisSecond := 0
	for i := 0; i < 3000; i++ {
		if i%100 == 0 {
			acceptedThisSecond = 0
		}
		if th.Allow() {
			sent++
			ok := acceptedThisSecond < 10
			if ok {
				acceptedThisSecond++
			}
			th.Done(ok)
		}
		clock.Advance(10 * time.Millisecond)
	}
	// In steady state the client sends about K x accepts = 20 per second,
	// about 20% of what it wants, instead of 100%.
	if ratio := float64(sent) / 3000; ratio > 0.35 || ratio < 0.15 {
		t.Fatalf("sent %.0f%% of the wanted requests, want about 20%%", ratio*100)
	}
	_, _, local := th.Totals()
	if int(local)+sent != 3000 {
		t.Fatalf("local %d + sent %d != 3000", local, sent)
	}
}

func TestThrottleWindowForgetsOldFailures(t *testing.T) {
	clock := NewManualClock(Epoch)
	th := NewThrottle(2, 10*time.Second, 10, clock, 3)
	for i := 0; i < 100; i++ {
		th.Done(false)
	}
	if th.Probability() < 0.9 {
		t.Fatalf("p = %v after 100 failures", th.Probability())
	}
	clock.Advance(11 * time.Second)
	if p := th.Probability(); p != 0 {
		t.Fatalf("p = %v after the window passed", p)
	}
}

func TestRetryBudget(t *testing.T) {
	b := NewRetryBudget(0.1, 2)
	if !b.TryRetry() || !b.TryRetry() || b.TryRetry() {
		t.Fatal("a full budget of 2 grants exactly 2 retries")
	}
	for i := 0; i < 10; i++ {
		b.OnFirstAttempt()
	}
	if !b.TryRetry() || b.TryRetry() {
		t.Fatal("10 first attempts at ratio 0.1 earn one retry")
	}
	for i := 0; i < 1000; i++ {
		b.OnFirstAttempt()
	}
	tokens, granted, denied := b.Stats()
	if tokens != 2 || granted != 3 || denied != 2 {
		t.Fatalf("tokens %v granted %d denied %d", tokens, granted, denied)
	}
}

func TestReadiness(t *testing.T) {
	clock := NewManualClock(Epoch)
	r := NewReadiness(0.05, 20, 2*time.Second, 4, clock)
	for i := 0; i < 10; i++ {
		r.Record(true)
	}
	if !r.Ready() {
		t.Fatal("fewer than minSamples requests: stay ready")
	}
	for i := 0; i < 90; i++ {
		r.Record(false)
	}
	if ratio, n := r.ShedRatio(); ratio != 0.1 || n != 100 {
		t.Fatalf("ratio %v of %v", ratio, n)
	}
	if r.Ready() {
		t.Fatal("10% shed over 5% threshold: not ready")
	}
	clock.Advance(3 * time.Second)
	if !r.Ready() {
		t.Fatal("ready again after a quiet window")
	}
}
