// Circuit breaker around store calls, driven by an injected clock.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"sync"
	"time"
)

// BreakerState is closed (calls flow), open (calls are short-circuited) or
// half-open (one probe call is let through to test the store).
type BreakerState int

// Breaker states.
const (
	Closed BreakerState = iota
	Open
	HalfOpen
)

func (s BreakerState) String() string {
	return [...]string{"closed", "open", "half-open"}[s]
}

// Breaker opens after Threshold consecutive failures, stays open for
// Cooldown, then lets one probe through: success closes it, failure opens
// it for another Cooldown.
//
// Why a limiter needs one: when the store is down, every request otherwise
// waits the full timeout before falling back. At 50k req/s and a 5 ms
// timeout that is 250 request-seconds of added latency per second, and the
// pile-up of waiting goroutines can take the gateway down with the store.
// An open breaker answers from the fallback in microseconds.
type Breaker struct {
	Threshold int
	Cooldown  time.Duration

	mu       sync.Mutex
	state    BreakerState
	failures int
	openedAt time.Time
	probing  bool
	opens    int
}

// NewBreaker returns a closed breaker.
func NewBreaker(threshold int, cooldown time.Duration) *Breaker {
	return &Breaker{Threshold: threshold, Cooldown: cooldown}
}

// Allow reports whether a call may go to the store now.
func (b *Breaker) Allow(now time.Time) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	switch b.state {
	case Open:
		if now.Sub(b.openedAt) < b.Cooldown {
			return false
		}
		b.state, b.probing = HalfOpen, true
		return true
	case HalfOpen:
		if b.probing {
			return false // one probe at a time
		}
		b.probing = true
		return true
	}
	return true
}

// Success records a call that answered in time. While the breaker is open it
// changes nothing: that answer belongs to a call that started before it
// opened, and only a probe after the cool-down may close it.
func (b *Breaker) Success() {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.state == Open {
		return
	}
	b.state, b.failures, b.probing = Closed, 0, false
}

// Failure records a timeout or an error.
func (b *Breaker) Failure(now time.Time) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.failures++
	if b.state == HalfOpen || b.failures >= b.Threshold {
		if b.state != Open {
			b.opens++
		}
		b.state, b.openedAt, b.probing = Open, now, false
	}
}

// State returns the current state.
func (b *Breaker) State() BreakerState {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.state
}

// Opens returns how many times the breaker has opened.
func (b *Breaker) Opens() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.opens
}
