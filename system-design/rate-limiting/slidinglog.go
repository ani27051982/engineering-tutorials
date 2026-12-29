// Sliding-window-log rate limiter that keeps every accepted timestamp per key
// for an exact limit with no boundary burst.
//
// Author: Animesh Kumar Dubey

package ratelimit

import "time"

// SlidingWindowLog keeps the timestamp of every accepted request in the
// last window and allows a new one only if fewer than Limit remain.
//
// When to pick it: you need an exact limit with no boundary burst, for
// example a strict "5 password attempts per 15 minutes". The cost is
// memory: up to Limit timestamps per key (a Redis sorted set per key), so
// it does not suit "10,000 requests per hour" style limits.
type SlidingWindowLog struct {
	limit  int
	window time.Duration
	clock  Clock
	keys   keyed[logState]
}

type logState struct {
	times []time.Time // accepted requests, oldest first
}

// NewSlidingWindowLog creates a sliding-window-log limiter.
func NewSlidingWindowLog(limit int, window time.Duration, clock Clock) *SlidingWindowLog {
	return &SlidingWindowLog{limit: limit, window: window, clock: clock}
}

// Allow implements Limiter.
func (l *SlidingWindowLog) Allow(key string) Decision {
	now := l.clock.Now()
	l.keys.mu.Lock()
	defer l.keys.mu.Unlock()
	s := l.keys.get(key)
	// Drop entries that have slid out: anything at or before now-window.
	cutoff := now.Add(-l.window)
	i := 0
	for i < len(s.times) && !s.times[i].After(cutoff) {
		i++
	}
	s.times = s.times[i:]
	if l.limit < 1 { // "block this key": there is no entry to wait for
		return Decision{Limit: l.limit, RetryAfter: l.window}
	}
	if len(s.times) >= l.limit {
		// The oldest entry leaving the window frees the next slot.
		// Rejected requests are deliberately NOT logged: logging them would
		// let a client that keeps retrying lock itself out forever.
		return Decision{Limit: l.limit, RetryAfter: s.times[0].Add(l.window).Sub(now),
			Reset: s.times[len(s.times)-1].Add(l.window).Sub(now)}
	}
	s.times = append(s.times, now)
	// The whole limit is back once the newest entry (this one) slides out.
	return Decision{Allowed: true, Limit: l.limit, Remaining: l.limit - len(s.times), Reset: l.window}
}
