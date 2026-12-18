// Clocks: the scheduler, the queue and the workers read time through Clock,
// so tests, scenarios and the simulation run on a virtual clock that moves
// only when they say so.
//
// Author: Animesh Kumar Dubey

package scheduler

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
// simulation (a Thursday, midnight UTC). A fixed epoch keeps golden files
// free of real dates.
var Epoch = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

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

// SkewedClock is another clock shifted by a fixed offset: a scheduler node
// whose clock runs ahead (positive skew) or behind (negative skew) of the
// database's clock.
type SkewedClock struct {
	Base Clock
	Skew time.Duration
}

// Now returns the base time plus the skew.
func (c SkewedClock) Now() time.Time { return c.Base.Now().Add(c.Skew) }

func clockOrReal(c Clock) Clock {
	if c == nil {
		return RealClock()
	}
	return c
}
