// Tests for the real and the virtual clock.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"testing"
	"time"
)

func TestRealClock(t *testing.T) {
	c := RealClock()
	start := c.Now()
	if err := c.Sleep(ctx0, 2*time.Millisecond); err != nil || time.Since(start) < 2*time.Millisecond {
		t.Errorf("slept %v, %v", time.Since(start), err)
	}
	ctx, cancel := c.WithTimeout(ctx0, time.Millisecond)
	defer cancel()
	wantErr(t, c.Sleep(ctx, time.Hour), context.DeadlineExceeded)
	wantErr(t, c.Err(ctx), context.DeadlineExceeded)
	wantErr(t, c.Sleep(ctx, 0), context.DeadlineExceeded)
}

func TestManualClockSleepMovesTheClock(t *testing.T) {
	c := NewManualClock(Epoch)
	moves := 0
	c.OnMove(func() { moves++ })
	if err := c.Sleep(ctx0, time.Second); err != nil || c.Now() != Epoch.Add(time.Second) || moves != 1 {
		t.Errorf("now %v after %d moves, %v", c.Now(), moves, err)
	}
	gone, cancel := context.WithCancel(ctx0)
	cancel()
	wantErr(t, c.Sleep(gone, time.Second), context.Canceled)
	wantErr(t, c.Err(gone), context.Canceled)
}

func TestVirtualDeadlineCutsASleepShort(t *testing.T) {
	c := NewManualClock(Epoch)
	outer, cancel := c.WithTimeout(ctx0, 100*time.Millisecond)
	defer cancel()
	inner, cancel := c.WithTimeout(outer, time.Hour) // must not extend the outer one
	defer cancel()
	if c.Err(inner) != nil {
		t.Error("the deadline is over before it began")
	}
	wantErr(t, c.Sleep(inner, time.Second), context.DeadlineExceeded)
	if c.Now() != Epoch.Add(100*time.Millisecond) {
		t.Errorf("slept until %v", c.Now())
	}
	wantErr(t, c.Err(inner), context.DeadlineExceeded)
}

func TestMeterCountsInsteadOfMovingTheClock(t *testing.T) {
	c := NewManualClock(Epoch)
	m := &Meter{}
	ctx, cancel := c.WithTimeout(WithMeter(ctx0, m), 50*time.Millisecond)
	defer cancel()
	if err := c.Sleep(ctx, 30*time.Millisecond); err != nil {
		t.Fatal(err)
	}
	wantErr(t, c.Sleep(ctx, 30*time.Millisecond), context.DeadlineExceeded)
	if m.Elapsed() != 50*time.Millisecond || c.Now() != Epoch {
		t.Errorf("meter %v, clock %v", m.Elapsed(), c.Now())
	}
}
