// Clocks: payment retries, acceptance timeouts, dispatch windows, rider
// liveness, rate limits and cache TTLs all read time through Clock, so tests
// and the simulation can run on a virtual clock that only moves when they
// say so.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"sync"
	"time"
)

// Clock tells the time. Production code uses RealClock; tests and the
// simulation use a ManualClock.
type Clock interface {
	Now() time.Time
}

type realClock struct{}

func (realClock) Now() time.Time { return time.Now() }

// RealClock returns the wall clock.
func RealClock() Clock { return realClock{} }

// Epoch is the start of every virtual clock in tests, scenarios and the
// simulation: 19:00 India Standard Time (13:30 UTC), the start of the dinner
// rush. A fixed epoch keeps golden files free of real dates.
var Epoch = time.Date(2026, 1, 1, 13, 30, 0, 0, time.UTC)

// IST is India Standard Time (UTC+05:30), the local time of the sample
// cities. Opening hours are compared in local time.
var IST = time.FixedZone("IST", 5*3600+30*60)

// MinuteOfDay returns minutes since local midnight in IST.
func MinuteOfDay(t time.Time) int {
	l := t.In(IST)
	return l.Hour()*60 + l.Minute()
}

// ManualClock moves only when Advance or Set is called. It is safe for
// concurrent use.
type ManualClock struct {
	mu sync.Mutex
	t  time.Time
}

// NewManualClock starts a manual clock at start.
func NewManualClock(start time.Time) *ManualClock { return &ManualClock{t: start} }

// Now returns the current virtual time.
func (c *ManualClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.t
}

// Advance moves the clock forward by d (time never goes backwards).
func (c *ManualClock) Advance(d time.Duration) {
	if d <= 0 {
		return
	}
	c.mu.Lock()
	c.t = c.t.Add(d)
	c.mu.Unlock()
}

// Set moves the clock to t if t is later than the current time.
func (c *ManualClock) Set(t time.Time) {
	c.mu.Lock()
	if t.After(c.t) {
		c.t = t
	}
	c.mu.Unlock()
}

func clockOrReal(c Clock) Clock {
	if c == nil {
		return RealClock()
	}
	return c
}

// OffsetClock is the wall clock shifted by a fixed offset. make run uses it
// so the server starts at 19:30 in the sample cities whatever the local
// time is, and the dinner menus are open.
type OffsetClock struct{ Offset time.Duration }

// Now returns the shifted wall-clock time.
func (c OffsetClock) Now() time.Time { return time.Now().Add(c.Offset) }

// OffsetTo returns the offset that makes the wall clock read hh:mm IST now.
func OffsetTo(hh, mm int) time.Duration {
	now := time.Now().In(IST)
	target := time.Date(now.Year(), now.Month(), now.Day(), hh, mm, 0, 0, IST)
	return target.Sub(now)
}
