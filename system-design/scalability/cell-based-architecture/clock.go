// Clocks. Every wait, timeout, lease and window in this lesson goes through
// Clock, so the worked examples and the property test run the same code on a
// virtual clock (internal/vclock) that the server runs on the real one.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"time"
)

// Clock tells the time, waits, and starts background work.
type Clock interface {
	Now() time.Time
	// Sleep waits for d, or until ctx ends and then returns its error.
	Sleep(ctx context.Context, d time.Duration) error
	// WithTimeout is context.WithTimeout on this clock.
	WithTimeout(ctx context.Context, d time.Duration) (context.Context, context.CancelFunc)
	// Go runs f next to the caller.
	Go(f func())
}

type realClock struct{}

// RealClock returns the wall clock.
func RealClock() Clock { return realClock{} }

func (realClock) Now() time.Time { return time.Now() }

func (realClock) Go(f func()) { go f() }

func (realClock) Sleep(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
		return ctx.Err()
	case <-ctx.Done():
		return ctx.Err()
	}
}

func (realClock) WithTimeout(ctx context.Context, d time.Duration) (context.Context, context.CancelFunc) {
	return context.WithTimeout(ctx, d)
}

// every calls f after each pause of d until ctx ends.
func every(ctx context.Context, clock Clock, d time.Duration, f func()) {
	for clock.Sleep(ctx, d) == nil {
		f()
	}
}
