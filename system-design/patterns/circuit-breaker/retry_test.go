// Unit tests for retry.go: the retry budget, full-jitter backoff and the
// Caller that combines retries, the breaker and per-attempt timeouts.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestRetryBudgetCapsRetriesToARatio(t *testing.T) {
	clock := NewManualClock(Epoch)
	b := NewRetryBudget(0.1, 0, 100, clock)
	for i := 0; i < 100; i++ {
		b.Deposit()
	}
	n := 0
	for b.TryWithdraw() {
		n++
	}
	if n != 10 {
		t.Fatalf("100 requests at 10%% allowed %d retries", n)
	}
	if allowed, denied := b.Stats(); allowed != 10 || denied != 1 {
		t.Fatalf("stats %d %d", allowed, denied)
	}
}

func TestRetryBudgetMinimumPerSecondAndBurstCap(t *testing.T) {
	clock := NewManualClock(Epoch)
	b := NewRetryBudget(0.5, 2, 3, clock)
	if !b.TryWithdraw() || !b.TryWithdraw() || b.TryWithdraw() {
		t.Fatal("2 retries per second are free, the third is not")
	}
	clock.Advance(time.Second)
	if !b.TryWithdraw() {
		t.Fatal("the floor refills every second")
	}
	for i := 0; i < 1000; i++ {
		b.Deposit()
	}
	b2 := 0
	clock.Advance(time.Second)
	for b.TryWithdraw() {
		b2++
	}
	if b2 != 2+3 {
		t.Fatalf("burst cap: got %d retries, want 2 free + 3 saved", b2)
	}
}

func TestBackoffFullJitterBounds(t *testing.T) {
	rng := newRand(3)
	for attempt := 1; attempt <= 8; attempt++ {
		ceiling := 10 * time.Millisecond << (attempt - 1)
		if ceiling > 200*time.Millisecond {
			ceiling = 200 * time.Millisecond
		}
		for i := 0; i < 200; i++ {
			d := Backoff(attempt, 10*time.Millisecond, 200*time.Millisecond, rng)
			if d < 0 || d > ceiling {
				t.Fatalf("attempt %d: %s outside [0, %s]", attempt, d, ceiling)
			}
		}
	}
	if Backoff(0, time.Second, 0, rng) != 0 || Backoff(3, 10*time.Millisecond, 0, nil) != 40*time.Millisecond {
		t.Fatal("edge cases")
	}
}

// newCaller builds a Caller over a count breaker on a manual clock with
// instant sleeps.
func newCaller(t *testing.T, attempts int, budget *RetryBudget, clock *ManualClock) (*Caller, *[]RetryOutcome) {
	t.Helper()
	cfg := DefaultConfig("")
	cfg.Clock = clock
	var outcomes []RetryOutcome
	return &Caller{
		Breakers: NewGroup(cfg, 10, 1),
		Retry:    NewRetryPolicy(attempts, time.Millisecond, 10*time.Millisecond, budget, 1),
		Sleep:    func(context.Context, time.Duration) error { return nil },
		OnRetry:  func(o RetryOutcome) { outcomes = append(outcomes, o) },
	}, &outcomes
}

func TestCallerRetriesTransientFailures(t *testing.T) {
	c, outcomes := newCaller(t, 3, nil, NewManualClock(Epoch))
	n := 0
	res, err := c.Do(context.Background(), "dep", func(context.Context) error {
		n++
		if n < 3 {
			return errTest
		}
		return nil
	})
	if err != nil || res.Attempts != 3 || len(*outcomes) != 2 {
		t.Fatalf("res %+v err %v outcomes %v", res, err, *outcomes)
	}
	// Every attempt was seen by the breaker.
	if c := c.Breakers.Get("dep").Snapshot().Counters; c.Failures != 2 || c.Successes != 1 {
		t.Fatalf("breaker saw %+v", c)
	}
}

func TestCallerDoesNotRetryNotAFailureOrRejection(t *testing.T) {
	clock := NewManualClock(Epoch)
	c, outcomes := newCaller(t, 3, nil, clock)
	res, err := c.Do(context.Background(), "dep", func(context.Context) error { return NotAFailure(errors.New("404")) })
	if err == nil || res.Attempts != 1 || (*outcomes)[0] != RetryNotRetryable {
		t.Fatalf("404 retried: %+v %v", res, *outcomes)
	}
	for i := 0; i < 20; i++ {
		_, _ = c.Do(context.Background(), "dep", func(context.Context) error { return errTest })
	}
	calls := 0
	res, err = c.Do(context.Background(), "dep", func(context.Context) error { calls++; return nil })
	if !IsRejected(err) || !res.Rejected || calls != 0 || res.Attempts != 1 || res.State != Open {
		t.Fatalf("open breaker: %+v %v calls %d", res, err, calls)
	}
}

func TestCallerStopsWhenTheBudgetIsSpent(t *testing.T) {
	c, outcomes := newCaller(t, 3, NewRetryBudget(0.1, 0, 10, NewManualClock(Epoch)), NewManualClock(Epoch))
	attempts := 0
	for i := 0; i < 10; i++ {
		res, _ := c.Do(context.Background(), "dep-"+string(rune('a'+i)), func(context.Context) error { return errTest })
		attempts += res.Attempts
	}
	// 10 requests deposit 1 retry in total: only the tenth request gets
	// its one retry, and is then denied a second.
	if attempts != 11 {
		t.Fatalf("10 failing requests made %d attempts, want 11", attempts)
	}
	exhausted := 0
	for _, o := range *outcomes {
		if o == RetryBudgetExhausted {
			exhausted++
		}
	}
	if exhausted != 10 {
		t.Fatalf("outcomes %v", *outcomes)
	}
}

func TestCallerAppliesPerAttemptTimeout(t *testing.T) {
	c, _ := newCaller(t, 2, nil, NewManualClock(Epoch))
	c.Timeout = 5 * time.Millisecond
	res, err := c.Do(context.Background(), "dep", func(ctx context.Context) error {
		<-ctx.Done()
		return ctx.Err()
	})
	if !errors.Is(err, context.DeadlineExceeded) || res.Attempts != 2 {
		t.Fatalf("res %+v err %v", res, err)
	}
	if c.Breakers.Get("dep").Snapshot().Counters.Failures != 2 {
		t.Fatal("timeouts are failures")
	}
}

func TestCallerStopsWhenTheCallerGivesUp(t *testing.T) {
	c, _ := newCaller(t, 5, nil, NewManualClock(Epoch))
	ctx, cancel := context.WithCancel(context.Background())
	res, err := c.Do(ctx, "dep", func(context.Context) error {
		cancel()
		return errTest
	})
	if err == nil || res.Attempts != 1 {
		t.Fatalf("kept retrying after the caller left: %+v", res)
	}
}

func TestRealSleepHonoursContext(t *testing.T) {
	c := &Caller{}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := c.sleep(ctx, time.Hour); err == nil {
		t.Fatal("sleep ignored a cancelled context")
	}
	if err := c.sleep(context.Background(), time.Microsecond); err != nil {
		t.Fatal(err)
	}
}
