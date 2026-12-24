// The circuit breaker in front of the store. A dead store must cost one
// quick refusal, not one timeout, per check. See patterns/circuit-breaker
// for windows, failure rates and shared breakers; this one counts failures
// in a row.
//
//	closed    --(Failures in a row)-->       open
//	open      --(OpenFor has passed)-->      half-open: exactly one probe
//	half-open --(probe answered)-->          closed
//	half-open --(probe failed)-->            open
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"errors"
	"sync"
	"time"
)

// BreakerState is closed, half-open or open. The numbers are the values of
// the breaker gauge in /metrics.
type BreakerState int

// The states.
const (
	Closed BreakerState = iota
	HalfOpen
	Open
)

// String names the state.
func (s BreakerState) String() string { return [...]string{"closed", "half-open", "open"}[s] }

// Breaker guards the calls to one place.
type Breaker struct {
	Failures int           // in a row, to open
	OpenFor  time.Duration // before a probe is let through
	Timeout  time.Duration // of one call
	clock    Clock

	mu       sync.Mutex
	state    BreakerState
	row      int
	openedAt time.Time
	opened   int
}

// NewBreaker creates a closed breaker.
func NewBreaker(clock Clock, failures int, openFor, timeout time.Duration) *Breaker {
	return &Breaker{Failures: failures, OpenFor: openFor, Timeout: timeout, clock: clock}
}

// State returns the state as the next call would find it.
func (b *Breaker) State() BreakerState {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.state == Open && b.clock.Now().Sub(b.openedAt) >= b.OpenFor {
		return HalfOpen
	}
	return b.state
}

// Opened returns how often the breaker has opened.
func (b *Breaker) Opened() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.opened
}

// allow admits a call or not. Once the wait is over it admits exactly one
// call, the probe, and refuses all others until that one is done.
func (b *Breaker) allow() (ok, probe bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	switch {
	case b.state == Closed:
		return true, false
	case b.state == Open && b.clock.Now().Sub(b.openedAt) >= b.OpenFor:
		b.state = HalfOpen
		return true, true
	}
	return false, false
}

type outcome int

const (
	answered outcome = iota
	failed
	unknown // the caller went away before the store could answer
)

func (b *Breaker) done(o outcome, probe bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if !probe && b.state != Closed {
		return // a call from before the breaker opened says nothing new
	}
	switch {
	case o == answered:
		b.state, b.row = Closed, 0
	case o == failed:
		b.row++
		if probe || b.row >= b.Failures {
			b.state, b.row, b.openedAt = Open, 0, b.clock.Now()
			b.opened++
		}
	case probe:
		// The probe's caller left, so it proved nothing. Go back to open with
		// the wait already over: the next call is the probe. Staying half-open
		// would refuse every call for ever.
		b.state = Open
	}
}

// Do calls f with the breaker's timeout, or returns ErrBreakerOpen without
// calling it. Only a store that is down or too slow counts as a failure: an
// answer such as "that version is gone" proves that the store works, and a
// caller that gave up proves nothing.
func (b *Breaker) Do(ctx context.Context, f func(context.Context) error) error {
	ok, probe := b.allow()
	if !ok {
		return ErrBreakerOpen
	}
	limited, cancel := b.clock.WithTimeout(ctx, b.Timeout)
	defer cancel()
	err := f(limited)
	switch {
	case b.clock.Err(ctx) != nil:
		b.done(unknown, probe)
	case errors.Is(err, context.DeadlineExceeded):
		b.done(failed, probe)
		err = ErrStoreSlow
	case errors.Is(err, ErrStoreDown):
		b.done(failed, probe)
	default:
		b.done(answered, probe)
	}
	return err
}
