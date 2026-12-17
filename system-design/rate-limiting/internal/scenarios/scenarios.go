// Package scenarios holds the deterministic timelines behind the regression
// golden files. cmd/golden writes their output to tests/regression/golden
// and the regression tests replay them, so both always use the same script.
// The single-limiter timelines live here; the distributed load-test
// scenarios come from package sim (the same numbers make load-test prints).
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/sim"
)

// Start is the fixed start time of every timeline, aligned to a minute.
var Start = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// Event is one request in a timeline.
type Event struct {
	AtMs int    `json:"at_ms"`
	Key  string `json:"key"`
}

// Result is what a limiter decided for one Event.
type Result struct {
	AtMs         int    `json:"at_ms"`
	Key          string `json:"key"`
	Allowed      bool   `json:"allowed"`
	Remaining    int    `json:"remaining"`
	RetryAfterMs int64  `json:"retry_after_ms"`
	DelayMs      int64  `json:"delay_ms"`
}

// Timeline is shared by every algorithm so their outputs can be compared
// side by side: a burst, a trickle, a burst straddling the 1 s window
// boundary, and a second client that must not be affected by the first.
func Timeline() []Event {
	ms := []int{0, 50, 100, 150, 200, 400, 700, 900, 950, 980, 1000, 1010, 1020, 1300, 1700, 2100, 2500, 3600}
	out := make([]Event, 0, len(ms)+3)
	for _, m := range ms {
		out = append(out, Event{m, "alice"})
	}
	out = append(out, Event{960, "bob"}, Event{970, "bob"}, Event{1005, "bob"})
	// Keep events in time order (stable for equal times).
	for i := 1; i < len(out); i++ {
		for j := i; j > 0 && out[j].AtMs < out[j-1].AtMs; j-- {
			out[j], out[j-1] = out[j-1], out[j]
		}
	}
	return out
}

// factories build each limiter with comparable settings: 3 requests per
// second (window limiters), or a bucket of 3 refilling/draining at 3/s.
func factories(clock ratelimit.Clock) map[string]ratelimit.Limiter {
	return map[string]ratelimit.Limiter{
		"fixed_window":           ratelimit.NewFixedWindow(3, time.Second, clock),
		"sliding_window_log":     ratelimit.NewSlidingWindowLog(3, time.Second, clock),
		"sliding_window_counter": ratelimit.NewSlidingWindowCounter(3, time.Second, clock),
		"token_bucket":           ratelimit.NewTokenBucket(3, 3, clock),
		"leaky_bucket":           ratelimit.NewLeakyBucket(3, 3, clock),
	}
}

// Run replays the timeline against one algorithm.
func Run(name string) []Result {
	clock := ratelimit.NewFakeClock(Start)
	l := factories(clock)[name]
	events := Timeline()
	out := make([]Result, 0, len(events))
	now := 0
	for _, e := range events {
		clock.Advance(time.Duration(e.AtMs-now) * time.Millisecond)
		now = e.AtMs
		d := l.Allow(e.Key)
		out = append(out, Result{
			AtMs: e.AtMs, Key: e.Key, Allowed: d.Allowed, Remaining: d.Remaining,
			RetryAfterMs: d.RetryAfter.Milliseconds(), DelayMs: d.Delay.Milliseconds(),
		})
	}
	return out
}

// Names lists the algorithms in a stable order.
func Names() []string {
	return []string{"fixed_window", "sliding_window_log", "sliding_window_counter", "token_bucket", "leaky_bucket"}
}

// All returns golden-file name -> content.
func All() map[string]any {
	out := map[string]any{}
	summary := map[string]int{}
	for _, n := range Names() {
		rs := Run(n)
		out[n] = rs
		for _, r := range rs {
			if r.Allowed {
				summary[n]++
			}
		}
	}
	out["summary_allowed_counts"] = map[string]any{"events": len(Timeline()), "allowed": summary}
	for name, v := range sim.RunAll().Golden() {
		out[name] = v
	}
	return out
}
