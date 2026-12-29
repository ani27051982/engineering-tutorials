// The link from a region to the main region, with a small circuit breaker.
// When the main region cannot be reached, every call would otherwise wait
// for its timeout; after a few failures the breaker answers at once, and
// one call after each cool-down checks whether the link is back. A failed
// trial starts the cool-down again when it ends, so there is one trial per
// timeout plus cool-down. The full pattern is in ../../patterns/circuit-breaker.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"errors"
	"sync"
	"time"
)

// ErrMainUnreachable is returned when a read or write needs the main region
// and cannot reach it.
var ErrMainUnreachable = errors.New("the main region cannot be reached")

// Link is one region's connection to the main region. It is safe for
// concurrent use.
type Link struct {
	mu        sync.Mutex
	down      bool
	failures  int // in a row
	openUntil time.Time
	maxFail   int
	coolDown  time.Duration
	fastFails int64
}

// NewLink creates a working link whose breaker opens after maxFail failures
// in a row and lets one trial call through after each coolDown.
func NewLink(maxFail int, coolDown time.Duration) *Link {
	return &Link{maxFail: maxFail, coolDown: coolDown}
}

// SetDown cuts or restores the link.
func (l *Link) SetDown(down bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.down = down
}

// Down reports whether the link is cut. A caller learns it only by waiting
// for a timeout, which is what Service and the simulation charge for it.
func (l *Link) Down() bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.down
}

// Allow reports whether a call may be tried now. While the breaker is open
// it says no, except to one trial call per cool-down.
func (l *Link) Allow(now time.Time) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.failures < l.maxFail {
		return true
	}
	if now.Before(l.openUntil) {
		l.fastFails++
		return false
	}
	l.openUntil = now.Add(l.coolDown) // this caller is the trial; the others keep failing fast
	return true
}

// Report tells the breaker how a call ended.
func (l *Link) Report(ok bool, now time.Time) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if ok {
		l.failures = 0
		return
	}
	l.failures++
	if l.failures >= l.maxFail {
		l.openUntil = now.Add(l.coolDown)
	}
}

// Open reports whether the breaker is open.
func (l *Link) Open() bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.failures >= l.maxFail
}

// FastFails returns how many calls the open breaker answered without trying.
func (l *Link) FastFails() int64 {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.fastFails
}
