// Clocks. Every time-dependent part of the gateway (token expiry, token
// buckets, the circuit breaker, the response cache, key retirement) takes a
// Clock instead of calling time.Now, so tests and the simulation can move
// time by hand and get the same answer on every run.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"sync"
	"time"
)

// Clock returns the current time.
type Clock func() time.Time

// orNow returns c, or time.Now when c is nil.
func (c Clock) orNow() Clock {
	if c == nil {
		return time.Now
	}
	return c
}

// ManualClock is a clock that only moves when told to. Safe for concurrent use.
type ManualClock struct {
	mu sync.Mutex
	t  time.Time
}

// NewManualClock starts at t.
func NewManualClock(t time.Time) *ManualClock { return &ManualClock{t: t} }

// Now returns the current manual time; pass m.Now where a Clock is wanted.
func (m *ManualClock) Now() time.Time {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.t
}

// Advance moves the clock forward by d.
func (m *ManualClock) Advance(d time.Duration) {
	m.mu.Lock()
	m.t = m.t.Add(d)
	m.mu.Unlock()
}

// Set moves the clock to t.
func (m *ManualClock) Set(t time.Time) {
	m.mu.Lock()
	m.t = t
	m.mu.Unlock()
}
