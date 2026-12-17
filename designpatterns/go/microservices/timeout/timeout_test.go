// Unit tests for timeout.go in the timeout package.
//
// Author: Animesh Kumar Dubey

package timeout_test

import (
	"errors"
	"reflect"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/timeout"
)

const ms = time.Millisecond

func TestFastAnswerIsReturned(t *testing.T) {
	c := timeout.NewManualClock(0)
	sim := &timeout.SimulatedDownstream{Clock: c, Duration: 40 * ms}
	if err := timeout.NewTimeLimiter(c.Now).Call(100*ms, sim.Call); err != nil {
		t.Fatal(err)
	}
	if c.Now().UnixMilli() != 40 {
		t.Fatalf("clock at %d", c.Now().UnixMilli())
	}
}

func TestSlowCallGivesUpAtTheTimeout(t *testing.T) {
	c := timeout.NewManualClock(0)
	sim := &timeout.SimulatedDownstream{Clock: c, Duration: 250 * ms}
	if err := timeout.NewTimeLimiter(c.Now).Call(100*ms, sim.Call); !errors.Is(err, timeout.ErrCallTimeout) {
		t.Fatalf("got %v", err)
	}
	if c.Now().UnixMilli() != 100 {
		t.Fatalf("caller waited until %d", c.Now().UnixMilli())
	}
}

func TestFinishingExactlyAtTheTimeoutIsInTime(t *testing.T) {
	c := timeout.NewManualClock(0)
	sim := &timeout.SimulatedDownstream{Clock: c, Duration: 100 * ms}
	if err := timeout.NewTimeLimiter(c.Now).Call(100*ms, sim.Call); err != nil {
		t.Fatal(err)
	}
}

func TestDownstreamIgnoringItsTimeoutStillTimesOut(t *testing.T) {
	c := timeout.NewManualClock(0)
	ignores := func(time.Duration) error { c.Advance(500 * ms); return nil }
	if err := timeout.NewTimeLimiter(c.Now).Call(100*ms, ignores); !errors.Is(err, timeout.ErrCallTimeout) {
		t.Fatalf("got %v", err)
	}
}

func TestDeadlinePassesDownTheRemainingBudget(t *testing.T) {
	c := timeout.NewManualClock(0)
	d, _ := timeout.NewDeadline(c.Now, 1000*ms)
	var given []time.Duration
	recording := func(limit time.Duration) error {
		given = append(given, limit)
		c.Advance(300 * ms)
		return nil
	}
	_ = d.Call(recording)
	_ = d.CallWithTimeout(recording, 500*ms)
	_ = d.CallWithTimeout(recording, 10*time.Second)
	if want := []time.Duration{1000 * ms, 500 * ms, 400 * ms}; !reflect.DeepEqual(given, want) {
		t.Fatalf("given %v, want %v", given, want)
	}
	if d.Remaining() != 100*ms {
		t.Fatalf("remaining %v", d.Remaining())
	}
}

func TestSpentDeadlineStopsWithoutCalling(t *testing.T) {
	c := timeout.NewManualClock(0)
	d, _ := timeout.NewDeadline(c.Now, 100*ms)
	slow := &timeout.SimulatedDownstream{Clock: c, Duration: 500 * ms}
	if err := d.Call(slow.Call); !errors.Is(err, timeout.ErrCallTimeout) {
		t.Fatalf("first: %v", err)
	}
	if !d.IsExpired() {
		t.Fatal("not expired")
	}
	if err := d.Call(slow.Call); !errors.Is(err, timeout.ErrDeadlineExceeded) {
		t.Fatalf("second: %v", err)
	}
	if slow.Calls != 1 {
		t.Fatalf("calls %d", slow.Calls)
	}
	c.Advance(50 * ms)
	if d.Remaining() != 0 {
		t.Fatalf("remaining %v", d.Remaining())
	}
}

func TestInvalidArguments(t *testing.T) {
	c := timeout.NewManualClock(0)
	if _, err := timeout.NewDeadline(c.Now, -ms); !errors.Is(err, timeout.ErrInvalidTimeout) {
		t.Errorf("negative budget: %v", err)
	}
	ok := func(time.Duration) error { return nil }
	if err := timeout.NewTimeLimiter(c.Now).Call(0, ok); !errors.Is(err, timeout.ErrInvalidTimeout) {
		t.Errorf("zero timeout: %v", err)
	}
	d, _ := timeout.NewDeadline(c.Now, 100*ms)
	if err := d.CallWithTimeout(ok, 0); !errors.Is(err, timeout.ErrInvalidTimeout) {
		t.Errorf("zero per-call timeout: %v", err)
	}
	neg := &timeout.SimulatedDownstream{Clock: c, Duration: -5 * ms}
	if err := neg.Call(ms); !errors.Is(err, timeout.ErrInvalidTimeout) {
		t.Errorf("negative duration: %v", err)
	}
}
