// Tests for the circuit breaker: opening, the single probe, slow calls, callers that leave.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"testing"
	"time"
)

func TestBreakerOpensAndLetsOneProbeThrough(t *testing.T) {
	clock := NewManualClock(Epoch)
	b := NewBreaker(clock, 2, time.Second, 100*time.Millisecond)
	calls := 0
	do := func(err error) error {
		return b.Do(ctx0, func(context.Context) error { calls++; return err })
	}
	wantErr(t, do(ErrStoreDown), ErrStoreDown)
	if do(nil) != nil || b.State() != Closed {
		t.Fatal("one failure must not open it, and an answer starts the count again")
	}
	do(ErrStoreDown)
	do(ErrStoreDown)
	if b.State() != Open || b.State().String() != "open" || b.Opened() != 1 {
		t.Fatalf("state %v", b.State())
	}
	calls = 0
	wantErr(t, do(nil), ErrBreakerOpen)
	if calls != 0 {
		t.Error("an open breaker asked the store")
	}
	clock.Advance(time.Second)
	if b.State() != HalfOpen {
		t.Errorf("state %v after the wait", b.State())
	}
	// While the probe is under way, everybody else is refused.
	err := b.Do(ctx0, func(context.Context) error {
		if b.State() != HalfOpen {
			t.Errorf("state %v during the probe", b.State())
		}
		wantErr(t, do(nil), ErrBreakerOpen)
		return ErrStoreDown
	})
	wantErr(t, err, ErrStoreDown)
	if b.State() != Open || b.Opened() != 2 {
		t.Errorf("a failed probe opens it again: %v", b.State())
	}
	clock.Advance(time.Second)
	if do(nil) != nil || b.State() != Closed {
		t.Errorf("a good probe closes it: %v", b.State())
	}
}

func TestSlowIsAFailureAndAnAnswerIsNot(t *testing.T) {
	clock := NewManualClock(Epoch)
	b := NewBreaker(clock, 1, time.Second, 100*time.Millisecond)
	wantErr(t, b.Do(ctx0, func(context.Context) error { return ErrVersionGone }), ErrVersionGone)
	if b.State() != Closed {
		t.Error("a store that says no is alive")
	}
	err := b.Do(ctx0, func(ctx context.Context) error { return clock.Sleep(ctx, time.Hour) })
	wantErr(t, err, ErrStoreSlow)
	if b.State() != Open {
		t.Error("a store that is too slow counts as failed")
	}
}

// The caller of the probe goes away. The breaker used to stay half-open for
// ever and refuse everybody.
func TestAbandonedProbeMakesRoomForTheNextOne(t *testing.T) {
	clock := NewManualClock(Epoch)
	b := NewBreaker(clock, 1, time.Second, 100*time.Millisecond)
	_ = b.Do(ctx0, func(context.Context) error { return ErrStoreDown })
	clock.Advance(time.Second)
	gone, cancel := context.WithCancel(ctx0)
	wantErr(t, b.Do(gone, func(ctx context.Context) error { cancel(); return ctx.Err() }), context.Canceled)
	if err := b.Do(ctx0, func(context.Context) error { return nil }); err != nil || b.State() != Closed {
		t.Errorf("the next probe: %v, state %v", err, b.State())
	}
	// A caller that leaves while the breaker is closed changes nothing.
	left, cancel2 := context.WithCancel(ctx0)
	_ = b.Do(left, func(ctx context.Context) error { cancel2(); return ctx.Err() })
	if b.State() != Closed {
		t.Error("a caller that left opened the breaker")
	}
}

func TestLateAnswerFromBeforeTheOutageChangesNothing(t *testing.T) {
	b := NewBreaker(NewManualClock(Epoch), 1, time.Second, time.Hour)
	_ = b.Do(ctx0, func(context.Context) error {
		_ = b.Do(ctx0, func(context.Context) error { return ErrStoreDown }) // opens meanwhile
		return nil
	})
	if b.State() != Open {
		t.Errorf("state %v", b.State())
	}
}
