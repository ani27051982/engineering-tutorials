// Package crawler is a small, polite web crawler built to teach the classic
// crawler design: URL normalisation and a seen set, a URL frontier with one
// queue per host and a crawl delay, robots.txt, link extraction, depth and
// page limits, near-duplicate detection with SimHash, and a worker pool.
//
// Every source of non-determinism is injected (the Clock, the Fetcher), so a
// whole crawl can be replayed exactly in tests and golden files.
//
// Author: Animesh Kumar Dubey
package crawler

import (
	"context"
	"sync"
	"time"
)

// Clock is the crawler's only source of time. The frontier asks it when a
// host may be contacted again, and the coordinator sleeps on it while every
// host is still inside its crawl delay.
type Clock interface {
	Now() time.Time
	Sleep(d time.Duration)
}

// SystemClock is the real wall clock.
type SystemClock struct{}

// Now implements Clock.
func (SystemClock) Now() time.Time { return time.Now() }

// Sleep implements Clock.
func (SystemClock) Sleep(d time.Duration) { time.Sleep(d) }

// SleepContext sleeps for d, or until ctx is cancelled if that comes first.
func (SystemClock) SleepContext(ctx context.Context, d time.Duration) {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
	case <-ctx.Done():
	}
}

// sleepContext waits on clock so that a cancelled crawl does not sit out a
// long crawl delay. A Clock without SleepContext (FakeClock never blocks)
// just sleeps.
func sleepContext(ctx context.Context, clock Clock, d time.Duration) {
	if c, ok := clock.(interface {
		SleepContext(context.Context, time.Duration)
	}); ok {
		c.SleepContext(ctx, d)
		return
	}
	clock.Sleep(d)
}

// FakeClock is a manual clock for tests. Sleep does not block: it moves the
// clock forward, so a crawl with a 2 s crawl delay runs in microseconds
// while every recorded timestamp is exactly what a real crawl would show.
type FakeClock struct {
	mu  sync.Mutex
	now time.Time
}

// NewFakeClock returns a FakeClock that starts at t.
func NewFakeClock(t time.Time) *FakeClock { return &FakeClock{now: t} }

// Now implements Clock.
func (c *FakeClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

// Sleep implements Clock by advancing the clock (never blocking).
func (c *FakeClock) Sleep(d time.Duration) { c.Advance(d) }

// Advance moves the clock by d (which may be negative, to simulate a step).
func (c *FakeClock) Advance(d time.Duration) {
	c.mu.Lock()
	c.now = c.now.Add(d)
	c.mu.Unlock()
}
