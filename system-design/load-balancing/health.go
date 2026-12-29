// Passive health tracking that ejects a backend for a cooldown after
// consecutive failures, then readmits it on probation.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"sync"
	"time"
)

// Clock returns the current time. It is injected so that tests can move
// time forward instead of sleeping.
type Clock func() time.Time

// PassiveHealth tracks backend health from real traffic, without probes.
//
// After MaxFails consecutive failures a backend is ejected for Cooldown.
// When the cooldown ends the backend is let back in on probation: one more
// failure ejects it again immediately, one success clears the record. This
// is the same idea as nginx's max_fails/fail_timeout and Envoy's outlier
// detection.
//
// Passive checks cost nothing and see exactly what users see, but they only
// learn from failed user requests. Active checks (a GET /healthz loop) find
// a dead backend before users do. Production systems usually run both.
type PassiveHealth struct {
	mu       sync.Mutex
	maxFails int
	cooldown time.Duration
	now      Clock
	state    map[*Backend]*healthState
}

type healthState struct {
	fails        int
	ejectedUntil time.Time
	probation    bool
}

// NewPassiveHealth creates a tracker. maxFails below 1 becomes 1; a nil
// clock means time.Now.
func NewPassiveHealth(maxFails int, cooldown time.Duration, now Clock) *PassiveHealth {
	if maxFails < 1 {
		maxFails = 1
	}
	if now == nil {
		now = time.Now
	}
	return &PassiveHealth{maxFails: maxFails, cooldown: cooldown, now: now, state: map[*Backend]*healthState{}}
}

func (h *PassiveHealth) get(b *Backend) *healthState {
	s, ok := h.state[b]
	if !ok {
		s = &healthState{}
		h.state[b] = s
	}
	return s
}

// Alive reports whether b may receive traffic now. Its signature matches
// the alive argument of Strategy.Pick.
func (h *PassiveHealth) Alive(b *Backend) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	s := h.get(b)
	if s.ejectedUntil.IsZero() {
		return true
	}
	if h.now().Before(s.ejectedUntil) {
		return false
	}
	// Cooldown over: readmit on probation.
	s.ejectedUntil = time.Time{}
	s.probation = true
	return true
}

// Success records a good response and clears the failure count. Counting
// only consecutive failures means a backend that fails 1% of requests is
// never ejected, which is what you want: occasional errors are normal.
func (h *PassiveHealth) Success(b *Backend) {
	h.mu.Lock()
	defer h.mu.Unlock()
	s := h.get(b)
	s.fails, s.probation = 0, false
}

// Failure records a failed request and ejects the backend when the limit
// is reached. It returns true if this call ejected the backend.
func (h *PassiveHealth) Failure(b *Backend) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	s := h.get(b)
	if !s.ejectedUntil.IsZero() {
		return false // already ejected; late failures from in-flight requests do not extend it
	}
	s.fails++
	if s.probation || s.fails >= h.maxFails {
		s.ejectedUntil = h.now().Add(h.cooldown)
		s.fails, s.probation = 0, false
		return true
	}
	return false
}

// Remove forgets b, for a backend that has left the pool.
func (h *PassiveHealth) Remove(b *Backend) {
	h.mu.Lock()
	defer h.mu.Unlock()
	delete(h.state, b)
}
