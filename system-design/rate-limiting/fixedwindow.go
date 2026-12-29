// Fixed-window rate limiter that counts requests per key in aligned time
// windows, accepting the boundary burst it allows.
//
// Author: Animesh Kumar Dubey

package ratelimit

import "time"

// FixedWindow allows Limit requests per key in each aligned window
// (for example 00:00:00-00:00:59, 00:01:00-00:01:59).
//
// When to pick it: you want the cheapest possible limiter (one counter and
// one timestamp per key; INCR + EXPIRE in Redis) and can tolerate its
// known flaw: a client can send Limit requests at the end of one window
// and Limit more at the start of the next, so up to 2x Limit can pass in a
// short span around the boundary.
type FixedWindow struct {
	limit  int
	window time.Duration
	clock  Clock
	keys   keyed[fixedState]
}

type fixedState struct {
	windowStart time.Time
	count       int
}

// NewFixedWindow creates a fixed-window limiter.
func NewFixedWindow(limit int, window time.Duration, clock Clock) *FixedWindow {
	return &FixedWindow{limit: limit, window: window, clock: clock}
}

// Allow implements Limiter.
func (f *FixedWindow) Allow(key string) Decision {
	now := f.clock.Now()
	// Truncate aligns windows to multiples of f.window since the zero time,
	// so all keys share boundaries, like a per-minute Redis key would.
	start := now.Truncate(f.window)
	f.keys.mu.Lock()
	defer f.keys.mu.Unlock()
	s := f.keys.get(key)
	if start.After(s.windowStart) {
		s.windowStart, s.count = start, 0
	}
	// If the clock stepped back over a window edge, stay in the newer window:
	// opening the older one again would hand out a second full limit.
	start = s.windowStart
	reset := start.Add(f.window).Sub(now) // the counter starts again at the next window
	if s.count >= f.limit {
		return Decision{Limit: f.limit, RetryAfter: reset, Reset: reset}
	}
	s.count++
	return Decision{Allowed: true, Limit: f.limit, Remaining: f.limit - s.count, Reset: reset}
}
