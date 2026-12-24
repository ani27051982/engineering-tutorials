// Clocks. Every wait, timeout, window and expiry in this lesson goes through
// Clock, so the worked examples and the load simulation run on a clock that
// only moves when they say so.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"sync"
	"time"
)

// Clock tells the time and waits. Production code uses RealClock; examples
// and simulations use a ManualClock.
type Clock interface {
	Now() time.Time
	// Sleep waits for d, or until ctx ends and then returns its error.
	Sleep(ctx context.Context, d time.Duration) error
	// WithTimeout is context.WithTimeout on this clock.
	WithTimeout(ctx context.Context, d time.Duration) (context.Context, context.CancelFunc)
	// Err is ctx.Err() on this clock.
	Err(ctx context.Context) error
}

type realClock struct{}

// RealClock returns the wall clock.
func RealClock() Clock { return realClock{} }

func (realClock) Now() time.Time { return time.Now() }

func (realClock) Sleep(ctx context.Context, d time.Duration) error {
	if d <= 0 {
		return ctx.Err()
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func (realClock) WithTimeout(ctx context.Context, d time.Duration) (context.Context, context.CancelFunc) {
	return context.WithTimeout(ctx, d)
}

func (realClock) Err(ctx context.Context) error { return ctx.Err() }

// Epoch is where every ManualClock of the lesson starts. A fixed date keeps
// golden files free of real ones.
var Epoch = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// ManualClock is a virtual clock. It is safe for concurrent use.
//
// Sleep moves the clock itself, which suits a script that does one thing at
// a time. When the context carries a Meter, Sleep only adds to that meter:
// the simulation uses it to let thousands of requests overlap in virtual
// time, each with its own elapsed time.
type ManualClock struct {
	mu     sync.Mutex
	t      time.Time
	onMove func()
}

// NewManualClock starts a manual clock at start.
func NewManualClock(start time.Time) *ManualClock { return &ManualClock{t: start} }

// OnMove sets a function to call after every move, such as "let the replicas
// apply what has arrived by now".
func (c *ManualClock) OnMove(f func()) {
	c.mu.Lock()
	c.onMove = f
	c.mu.Unlock()
}

// Now returns the current virtual time.
func (c *ManualClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.t
}

// Advance moves the clock forward by d.
func (c *ManualClock) Advance(d time.Duration) {
	c.mu.Lock()
	c.t = c.t.Add(d)
	f := c.onMove
	c.mu.Unlock()
	if f != nil {
		f()
	}
}

// Meter is the elapsed virtual time of one simulated request.
type Meter struct {
	mu      sync.Mutex
	elapsed time.Duration
}

// Elapsed returns the time spent so far.
func (m *Meter) Elapsed() time.Duration {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.elapsed
}

// Add adds d to the elapsed time.
func (m *Meter) Add(d time.Duration) {
	m.mu.Lock()
	m.elapsed += d
	m.mu.Unlock()
}

type meterKey struct{}
type deadlineKey struct{}

// WithMeter returns a context whose virtual sleeps are added to m.
func WithMeter(ctx context.Context, m *Meter) context.Context {
	return context.WithValue(ctx, meterKey{}, m)
}

// timeOf is the virtual time as the request in ctx sees it.
func (c *ManualClock) timeOf(ctx context.Context) time.Time {
	now := c.Now()
	if m, ok := ctx.Value(meterKey{}).(*Meter); ok {
		now = now.Add(m.Elapsed())
	}
	return now
}

// Sleep spends d of virtual time, or the time left until the virtual
// deadline of ctx and then returns context.DeadlineExceeded.
func (c *ManualClock) Sleep(ctx context.Context, d time.Duration) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	var err error
	if end, ok := ctx.Value(deadlineKey{}).(time.Time); ok {
		if left := end.Sub(c.timeOf(ctx)); left < d {
			d, err = max(left, 0), context.DeadlineExceeded
		}
	}
	if m, ok := ctx.Value(meterKey{}).(*Meter); ok {
		m.Add(d)
	} else if d > 0 {
		c.Advance(d)
	}
	return err
}

// WithTimeout sets a virtual deadline that Sleep obeys. An earlier deadline
// that ctx already has stays in force.
func (c *ManualClock) WithTimeout(ctx context.Context, d time.Duration) (context.Context, context.CancelFunc) {
	end := c.timeOf(ctx).Add(d)
	if old, ok := ctx.Value(deadlineKey{}).(time.Time); ok && old.Before(end) {
		end = old
	}
	return context.WithCancel(context.WithValue(ctx, deadlineKey{}, end))
}

// Err returns context.DeadlineExceeded once the virtual deadline is there.
func (c *ManualClock) Err(ctx context.Context) error {
	if end, ok := ctx.Value(deadlineKey{}).(time.Time); ok && !c.timeOf(ctx).Before(end) {
		return context.DeadlineExceeded
	}
	return ctx.Err()
}
