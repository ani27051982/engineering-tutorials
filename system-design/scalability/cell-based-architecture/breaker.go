// One circuit breaker per cell. A dead cell must cost its customers a quick
// refusal and everybody else nothing. This is the smallest breaker that does
// the job; patterns/circuit-breaker has windows, failure rates and more.
//
//	closed    --(Failures in a row)-->  open
//	open      --(OpenFor is over)-->    half-open: one call is the probe
//	half-open --(probe answered)-->     closed, otherwise open again
//
// Author: Animesh Kumar Dubey

package cells

import (
	"sync"
	"time"
)

type breaker struct {
	clock    Clock
	failures int           // in a row, to open
	openFor  time.Duration // before the probe

	mu       sync.Mutex
	turn     uint64 // grows whenever the breaker opens, closes or sends a probe
	row      int
	open     bool
	probing  bool
	openedAt time.Time
}

// allow admits a call and tells it in whose turn it runs. While the breaker
// is open it admits one probe per openFor.
func (b *breaker) allow() (turn uint64, ok bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if !b.open {
		return b.turn, true
	}
	if b.clock.Now().Sub(b.openedAt) < b.openFor || b.probing {
		return 0, false
	}
	b.probing = true
	b.turn++
	return b.turn, true
}

// done reports a call that allow has admitted. A caller that went away
// before the cell could answer proves nothing (known is false); if it was
// the probe, the next call becomes the probe. A slow call from an earlier
// turn says nothing about now: it may not end somebody else's probe.
func (b *breaker) done(turn uint64, ok, known bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if turn != b.turn {
		return
	}
	b.probing = false
	switch {
	case !known:
	case ok:
		if b.open {
			b.turn++
		}
		b.open, b.row = false, 0
	default:
		b.row++
		if b.open || b.row >= b.failures {
			b.open, b.openedAt = true, b.clock.Now()
			b.turn++
		}
	}
}

// isOpen reports whether calls are being refused.
func (b *breaker) isOpen() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.open
}

// limiter gives every customer a token bucket. See the rate-limiting lesson
// for limits that several routers share; here each router counts alone.
type limiter struct {
	clock Clock
	rate  float64 // per second
	burst float64

	mu      sync.Mutex
	buckets map[string]*bucket
}

type bucket struct {
	left float64
	last time.Time
}

// maxBuckets bounds the memory of the limiter.
const maxBuckets = 100_000

func (l *limiter) allow(customer string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.clock.Now()
	b := l.buckets[customer]
	if b == nil {
		if len(l.buckets) >= maxBuckets {
			l.buckets = map[string]*bucket{} // everybody starts with a full bucket again
		}
		b = &bucket{l.burst, now}
		l.buckets[customer] = b
	}
	b.left = min(l.burst, b.left+now.Sub(b.last).Seconds()*l.rate)
	b.last = now
	if b.left < 1 {
		return false
	}
	b.left--
	return true
}
