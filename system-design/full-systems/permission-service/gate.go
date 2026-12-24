// The simulated parts of the lesson: how long a store takes, how it fails,
// and the distance between two regions. The stores are maps in this
// process; everything that a real network and a real database would add is
// in this file.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"sync"
	"sync/atomic"
	"time"
)

// Fault is a way for a store to fail.
type Fault int32

// The faults.
const (
	FaultNone Fault = iota
	FaultDown       // every call fails at once
	FaultHang       // no call ever answers
)

// Gate is what a call passes before it reaches a store.
type Gate struct {
	clock Clock
	fault atomic.Int32
	mu    sync.Mutex
	delay func() time.Duration
	calls atomic.Int64
}

// SetFault makes the store fail (or work again).
func (g *Gate) SetFault(f Fault) { g.fault.Store(int32(f)) }

// SetDelay sets how long each call takes; nil means no time at all.
func (g *Gate) SetDelay(f func() time.Duration) {
	g.mu.Lock()
	g.delay = f
	g.mu.Unlock()
}

// Calls returns how many calls have arrived, failed ones included.
func (g *Gate) Calls() int64 { return g.calls.Load() }

func (g *Gate) enter(ctx context.Context) error {
	g.calls.Add(1)
	switch Fault(g.fault.Load()) {
	case FaultDown:
		return ErrStoreDown
	case FaultHang:
		if err := g.clock.Sleep(ctx, time.Hour); err != nil {
			return err
		}
		return ErrStoreDown
	}
	g.mu.Lock()
	var d time.Duration
	if g.delay != nil {
		d = g.delay()
	}
	g.mu.Unlock()
	return g.clock.Sleep(ctx, d)
}

// Link is the connection from a region to the main region.
type Link struct {
	RTT   time.Duration
	clock Clock
	cut   atomic.Bool
}

// SetCut cuts or repairs the link.
func (l *Link) SetCut(cut bool) { l.cut.Store(cut) }

// Cut reports whether the link is cut.
func (l *Link) Cut() bool { return l.cut.Load() }

// Cross spends one round trip, or fails if the link is cut.
func (l *Link) Cross(ctx context.Context) error {
	if l.cut.Load() {
		return ErrMainCut
	}
	return l.clock.Sleep(ctx, l.RTT)
}
