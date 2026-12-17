// Unit tests for hedge.go.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"errors"
	"sync/atomic"
	"testing"
	"time"
)

func TestLatencyTrackerQuantile(t *testing.T) {
	tr := NewLatencyTracker(100)
	if _, ok := tr.Quantile(0.5); ok {
		t.Fatal("empty tracker")
	}
	for i := 1; i <= 100; i++ {
		tr.Observe(time.Duration(i) * ms)
	}
	if p95, _ := tr.Quantile(0.95); p95 != 95*ms {
		t.Fatalf("p95 %v", p95)
	}
	for i := 0; i < 100; i++ { // the window slides: old samples are forgotten
		tr.Observe(time.Second)
	}
	if p50, _ := tr.Quantile(0.5); p50 != time.Second {
		t.Fatalf("p50 %v", p50)
	}
}

func TestHedgedLatency(t *testing.T) {
	cases := []struct {
		primary, backup, delay, want time.Duration
		hedged                       bool
	}{
		{10 * ms, 500 * ms, 50 * ms, 10 * ms, false}, // fast: no hedge
		{400 * ms, 10 * ms, 50 * ms, 60 * ms, true},  // slow primary: the hedge wins
		{70 * ms, 100 * ms, 50 * ms, 70 * ms, true},  // hedge sent but the primary still wins
		{50 * ms, 1 * ms, 50 * ms, 50 * ms, false},   // exactly at the delay: no hedge
	}
	for _, c := range cases {
		got, hedged := HedgedLatency(c.primary, c.backup, c.delay)
		if got != c.want || hedged != c.hedged {
			t.Fatalf("%+v: got %v %v", c, got, hedged)
		}
	}
}

func TestHedgerDelayFollowsTheTracker(t *testing.T) {
	h := &Hedger{Tracker: NewLatencyTracker(100), Quantile: 0.95, MinDelay: 5 * ms}
	if h.Delay() != 5*ms {
		t.Fatal("before any samples the minimum is used")
	}
	for i := 1; i <= 100; i++ {
		h.Tracker.Observe(time.Duration(i) * ms)
	}
	if h.Delay() != 95*ms {
		t.Fatal(h.Delay())
	}
}

func TestHedgeWinsOverASlowPrimaryAndCancelsIt(t *testing.T) {
	h := &Hedger{MinDelay: 10 * ms}
	var primaryCancelled atomic.Bool
	done := make(chan struct{})
	v, res, err := Do(context.Background(), h, nil, func(ctx context.Context, which int) (string, error) {
		if which == 1 {
			defer close(done)
			select {
			case <-ctx.Done():
				primaryCancelled.Store(true)
				return "", ctx.Err()
			case <-time.After(5 * time.Second):
				return "slow", nil
			}
		}
		return "hedge", nil
	})
	if err != nil || v != "hedge" || res.Winner != 2 || res.Sent != 2 {
		t.Fatalf("%v %+v %v", v, res, err)
	}
	<-done
	if !primaryCancelled.Load() {
		t.Fatal("the losing request was not cancelled")
	}
}

func TestNoHedgeWhenThePrimaryIsFast(t *testing.T) {
	h := &Hedger{MinDelay: time.Second}
	v, res, err := Do(context.Background(), h, nil, func(_ context.Context, which int) (int, error) { return which, nil })
	if err != nil || v != 1 || res.Sent != 1 {
		t.Fatalf("%v %+v %v", v, res, err)
	}
}

func TestHedgeBudgetLimitsHedges(t *testing.T) {
	h := &Hedger{MinDelay: ms, Budget: NewBudget(0.0, 1, 0)} // no tokens ever
	_, res, _ := Do(context.Background(), h, nil, func(ctx context.Context, which int) (int, error) {
		time.Sleep(20 * ms)
		return which, nil
	})
	if res.Sent != 1 {
		t.Fatalf("hedge sent without budget: %+v", res)
	}
}

func TestHedgeBothFail(t *testing.T) {
	h := &Hedger{MinDelay: ms}
	boom := errors.New("boom")
	_, res, err := Do(context.Background(), h, nil, func(ctx context.Context, which int) (int, error) {
		time.Sleep(10 * ms)
		return 0, boom
	})
	if !errors.Is(err, ErrBothFailed) || !errors.Is(err, boom) || res.Sent != 2 {
		t.Fatalf("%v %+v", err, res)
	}
}

func TestPrimaryFailingBeforeTheHedgeIsReturnedForTheRetryPolicy(t *testing.T) {
	h := &Hedger{MinDelay: time.Second}
	boom := errors.New("refused")
	_, res, err := Do(context.Background(), h, nil, func(context.Context, int) (int, error) { return 0, boom })
	if err != boom || res.Sent != 1 {
		t.Fatalf("%v %+v", err, res)
	}
}
