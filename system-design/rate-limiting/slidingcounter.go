// Sliding-window-counter rate limiter that estimates the rolling count from
// weighted current and previous fixed-window counters in integer arithmetic.
//
// Author: Animesh Kumar Dubey

package ratelimit

import "time"

// SlidingWindowCounter approximates a sliding window from two fixed-window
// counters: the current window's count plus the previous window's count
// weighted by how much of the previous window still overlaps the sliding
// window.
//
//	estimate = previous * (window - elapsed)/window + current
//
// When to pick it: the usual production default (Cloudflare reported 0.003%
// of requests misjudged across 400M requests). It removes most of the fixed
// window's boundary burst at the cost of two counters per key, and assumes
// requests in the previous window were evenly spread.
//
// The comparison is done in integer nanoseconds (multiplying both sides by
// window) instead of float64 fractions, so a request that lands exactly on
// the limit is never rejected because 0.7*10 came out as 7.000000000000001.
type SlidingWindowCounter struct {
	limit  int
	window time.Duration
	clock  Clock
	keys   keyed[counterState]
}

type counterState struct {
	windowStart time.Time
	current     int
	previous    int
}

// NewSlidingWindowCounter creates a sliding-window-counter limiter.
// limit*window must fit in an int64 of nanoseconds (limit 1,000,000 with a
// one-hour window is fine).
func NewSlidingWindowCounter(limit int, window time.Duration, clock Clock) *SlidingWindowCounter {
	return &SlidingWindowCounter{limit: limit, window: window, clock: clock}
}

// Allow implements Limiter.
func (c *SlidingWindowCounter) Allow(key string) Decision {
	now := c.clock.Now()
	start := now.Truncate(c.window)
	c.keys.mu.Lock()
	defer c.keys.mu.Unlock()
	if c.limit < 1 { // "block this key": waiting never helps, so just say one window
		return Decision{Limit: c.limit, RetryAfter: c.window}
	}
	s := c.keys.get(key)
	// If the clock stepped back over a window edge, stay at the start of the
	// newer window: going back would forget both counts and hand out a second
	// full limit. behind is how long the clock needs to catch up.
	var behind time.Duration
	if start.Before(s.windowStart) {
		start = s.windowStart
		behind = start.Sub(now)
	}
	switch {
	case s.windowStart.Equal(start):
		// same window, nothing to roll
	case s.windowStart.Add(c.window).Equal(start):
		s.previous, s.current, s.windowStart = s.current, 0, start // rolled one window
	default:
		s.previous, s.current, s.windowStart = 0, 0, start // idle for 2+ windows
	}
	w := int64(c.window)
	elapsed := int64(now.Sub(start) + behind) // 0 while the clock is behind
	// Everything below is "estimate * window", in nanoseconds.
	withThis := int64(s.previous)*(w-elapsed) + int64(s.current+1)*w
	budget := int64(c.limit) * w
	if withThis > budget {
		return Decision{Limit: c.limit, RetryAfter: behind + c.retryAfter(s, w, elapsed),
			Reset: behind + c.reset(s, w, elapsed)}
	}
	s.current++
	return Decision{Allowed: true, Limit: c.limit, Remaining: int((budget - withThis) / w),
		Reset: behind + c.reset(s, w, elapsed)}
}

// reset is how long until the estimate decays to zero: requests in the
// current window still weigh on the next one, so they are forgotten only at
// the end of the next window; a non-empty previous window is forgotten when
// this one ends.
func (c *SlidingWindowCounter) reset(s *counterState, w, elapsed int64) time.Duration {
	switch {
	case s.current > 0:
		return time.Duration(2*w - elapsed)
	case s.previous > 0:
		return time.Duration(w - elapsed)
	}
	return 0
}

// retryAfter returns the smallest t with
// previous*(window-elapsed-t) + (current+1)*window <= limit*window.
//
// If the current window alone is already full, waiting for it to end is not
// enough: the full window then becomes "previous" with weight 1 and decays
// only gradually, so the wait continues into the next window. Returning just
// "until the window ends" would send a client back while it is still over
// the limit.
func (c *SlidingWindowCounter) retryAfter(s *counterState, w, elapsed int64) time.Duration {
	untilEnd := w - elapsed
	if s.current+1 > c.limit {
		// Next window: previous' = current, current' = 0. Solve
		// current*(w - t') + w <= limit*w for the smallest t'.
		t := w - int64(c.limit-1)*w/int64(s.current)
		return time.Duration(untilEnd + t)
	}
	if s.previous == 0 {
		return time.Duration(untilEnd) // unreachable in practice: nothing to decay
	}
	spare := int64(c.limit-1-s.current) * w // room left for the weighted previous count
	t := w - elapsed - spare/int64(s.previous)
	return atLeast(time.Duration(t), time.Nanosecond)
}
