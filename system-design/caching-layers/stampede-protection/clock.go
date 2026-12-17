// Clocks: the cache entries, the lease service, the singleflight table and
// the warm-up schedule all read time through Clock, so tests and the
// simulation can run on a virtual clock that only moves when they say so.
//
// Author: Animesh Kumar Dubey

package stampede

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

// Epoch is the start time of every ManualClock built with
// NewManualClock(Epoch). A fixed epoch keeps golden files free of real dates.
var Epoch = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// ManualClock is a clock that moves only when Advance or Set is called. It
// is safe for concurrent use.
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

// Advance moves the clock forward by d (a negative d is ignored: time never
// goes backwards).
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
