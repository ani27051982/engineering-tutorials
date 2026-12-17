// Unit tests for policy.go: the decision function (attempts, Retry-After,
// deadlines, budgets) and Do with a fake clock.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"testing"
	"time"
)

var fail503 = Verdict{Retry: true, Reason: "status_503"}

// fakeClock advances only when the policy sleeps.
type fakeClock struct {
	now   time.Time
	slept []time.Duration
}

func (c *fakeClock) Now() time.Time { return c.now }
func (c *fakeClock) Sleep(_ context.Context, d time.Duration) error {
	c.slept = append(c.slept, d)
	c.now = c.now.Add(d)
	return nil
}

func withClock(p *Policy) (*Policy, *fakeClock) {
	c := &fakeClock{now: t0}
	p.Now, p.Sleep = c.Now, c.Sleep
	return p, c
}

func TestNextStopsAtMaxAttempts(t *testing.T) {
	p := &Policy{MaxAttempts: 3, Backoff: Fixed{D: 10 * ms}}
	for attempt, want := range map[int]bool{1: true, 2: true, 3: false} {
		if d := p.Next(attempt, fail503, 0, t0, time.Time{}); d.Retry != want {
			t.Fatalf("attempt %d: %+v", attempt, d)
		}
	}
	if d := p.Next(3, fail503, 0, t0, time.Time{}); d.Reason != StopMaxAttempts {
		t.Fatalf("reason %q", d.Reason)
	}
	if d := (&Policy{}).Next(1, fail503, 0, t0, time.Time{}); d.Retry {
		t.Fatal("the zero policy must not retry")
	}
}

func TestNextStopsOnNonRetryableAndPushback(t *testing.T) {
	p := &Policy{MaxAttempts: 5}
	if d := p.Next(1, Verdict{Reason: "status_404"}, 0, t0, time.Time{}); d.Retry || d.Reason != "status_404" {
		t.Fatalf("%+v", d)
	}
	if d := p.Next(1, Verdict{Reason: "pushback", Pushback: true}, 0, t0, time.Time{}); d.Retry || d.Reason != StopPushback {
		t.Fatalf("%+v", d)
	}
}

func TestNextUsesTheLongerOfBackoffAndRetryAfter(t *testing.T) {
	p := &Policy{MaxAttempts: 5, Backoff: Fixed{D: 500 * ms}}
	v := fail503
	v.RetryAfter = 2 * time.Second
	if d := p.Next(1, v, 0, t0, time.Time{}); d.Delay != 2*time.Second {
		t.Fatalf("got %v", d.Delay)
	}
	v.RetryAfter = 100 * ms
	if d := p.Next(1, v, 0, t0, time.Time{}); d.Delay != 500*ms {
		t.Fatalf("got %v", d.Delay)
	}
	v.RetryAfter = time.Minute // above the 30 s default limit
	if d := p.Next(1, v, 0, t0, time.Time{}); d.Retry || d.Reason != StopRetryAfter {
		t.Fatalf("%+v", d)
	}
}

func TestNextGivesUpWhenTheRetryCannotStartBeforeTheDeadline(t *testing.T) {
	p := &Policy{MaxAttempts: 5, Backoff: Fixed{D: 300 * ms}}
	if d := p.Next(1, fail503, 0, t0, t0.Add(301*ms)); !d.Retry {
		t.Fatalf("1 ms to spare: %+v", d)
	}
	if d := p.Next(1, fail503, 0, t0, t0.Add(300*ms)); d.Retry || d.Reason != StopDeadline {
		t.Fatalf("no time left: %+v", d)
	}
}

func TestNextChargesTheBudget(t *testing.T) {
	b := NewBudget(0.5, 10, 0)
	p := &Policy{MaxAttempts: 3, Budget: b}
	b.Deposit()
	b.Deposit() // one token
	if d := p.Next(1, fail503, 0, t0, time.Time{}); !d.Retry {
		t.Fatal("one token should allow one retry")
	}
	if d := p.Next(1, fail503, 0, t0, time.Time{}); d.Retry || d.Reason != StopBudget {
		t.Fatalf("%+v", d)
	}
	// A request that is not retried does not touch the budget.
	p.Next(1, Verdict{Reason: "status_404"}, 0, t0, time.Time{})
	if allowed, denied := b.Stats(); allowed != 1 || denied != 1 {
		t.Fatalf("allowed %d denied %d", allowed, denied)
	}
}

func TestTryTimeoutShrinksToTheDeadline(t *testing.T) {
	p := &Policy{PerTryTimeout: 300 * ms}
	if got := p.TryTimeout(t0, t0.Add(time.Second)); got != 300*ms {
		t.Fatal(got)
	}
	if got := p.TryTimeout(t0, t0.Add(120*ms)); got != 120*ms {
		t.Fatal(got)
	}
	if got := p.TryTimeout(t0, time.Time{}); got != 300*ms {
		t.Fatal(got)
	}
	if got := (&Policy{}).TryTimeout(t0, t0.Add(50*ms)); got != 50*ms {
		t.Fatal(got)
	}
}

func TestDoRetriesTransientFailuresThenSucceeds(t *testing.T) {
	p, clock := withClock(&Policy{MaxAttempts: 4, Backoff: Capped{Base: 100 * ms, Cap: time.Second}})
	calls := 0
	res := p.Do(context.Background(), true, func(_ context.Context, attempt int) Attempt {
		calls++
		if attempt != calls {
			t.Fatalf("attempt %d on call %d", attempt, calls)
		}
		if calls < 3 {
			return Attempt{Status: 503}
		}
		return Attempt{Status: 200}
	})
	if res.StopReason != StopOK || res.Attempts != 3 || res.Retries() != 2 {
		t.Fatalf("%+v", res)
	}
	if len(clock.slept) != 2 || clock.slept[0] != 100*ms || clock.slept[1] != 200*ms {
		t.Fatalf("slept %v", clock.slept)
	}
	if res.Elapsed != 300*ms {
		t.Fatalf("elapsed %v", res.Elapsed)
	}
}

func TestDoNeverRetriesAPostWithoutKey(t *testing.T) {
	p, _ := withClock(&Policy{MaxAttempts: 5})
	calls := 0
	res := p.Do(context.Background(), Idempotent("POST", ""), func(context.Context, int) Attempt {
		calls++
		return Attempt{Status: 503}
	})
	if calls != 1 || res.StopReason != "not_idempotent" {
		t.Fatalf("calls %d %+v", calls, res)
	}
}

func TestDoTurnsAHungAttemptIntoAPerTryTimeout(t *testing.T) {
	p := &Policy{MaxAttempts: 3, PerTryTimeout: 20 * ms, Sleep: NoSleep}
	res := p.Do(context.Background(), true, func(ctx context.Context, attempt int) Attempt {
		if attempt < 3 {
			<-ctx.Done() // hangs until the per-try timeout
			return Attempt{Err: ctx.Err()}
		}
		return Attempt{Status: 200}
	})
	if res.StopReason != StopOK || res.Attempts != 3 {
		t.Fatalf("%+v", res)
	}
	if res.Verdicts[0].Reason != "per_try_timeout" {
		t.Fatalf("verdict %+v", res.Verdicts[0])
	}
}

func TestDoStopsAtTheCallersDeadline(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 60*ms)
	defer cancel()
	p := &Policy{MaxAttempts: 100, Backoff: Fixed{D: 10 * ms}}
	calls := 0
	res := p.Do(ctx, true, func(context.Context, int) Attempt { calls++; return Attempt{Status: 503} })
	if res.StopReason != StopDeadline || calls < 2 || calls > 7 {
		t.Fatalf("calls %d %+v", calls, res)
	}
}

func TestDoDepositsOncePerCall(t *testing.T) {
	b := NewBudget(0.1, 10, 0)
	p := &Policy{MaxAttempts: 3, Budget: b, Sleep: NoSleep}
	for i := 0; i < 20; i++ {
		p.Do(context.Background(), true, func(context.Context, int) Attempt { return Attempt{Status: 200} })
	}
	if got := b.Balance(); got != 2 {
		t.Fatalf("balance %v, want 2", got)
	}
}
