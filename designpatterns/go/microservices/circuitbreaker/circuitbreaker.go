// Package circuitbreaker shows the Circuit Breaker pattern: after too many
// consecutive failures a remote call is not attempted at all for a while,
// which gives the failing service room to recover and lets callers fail fast
// instead of piling up on timeouts.
//
//	CLOSED    calls pass through; consecutive failures are counted and a
//	          success resets the count. Reaching the threshold -> OPEN.
//	OPEN      calls are rejected with ErrOpen without touching the backend,
//	          until resetTimeout has passed since the breaker opened.
//	HALF_OPEN the first call after the timeout is a trial: success -> CLOSED,
//	          failure -> OPEN again with a fresh timeout.
//
// The clock is injected so tests are deterministic. Behaviour matches
// fixtures/regression/circuitbreaker.json.
//
// Author: Animesh Kumar Dubey
package circuitbreaker

import (
	"errors"
	"fmt"
	"sync"
	"time"
)

// Sentinel errors.
var (
	// ErrOpen is returned when the breaker rejects a call.
	ErrOpen = errors.New("circuitbreaker: circuit open")
	// ErrInvalidConfig is returned by New for a non-positive threshold or
	// a negative timeout.
	ErrInvalidConfig = errors.New("circuitbreaker: invalid config")
)

// State is the breaker's mode.
type State int

// The three states.
const (
	Closed State = iota
	Open
	HalfOpen
)

// String returns "CLOSED", "OPEN" or "HALF_OPEN" (the fixture spelling).
func (s State) String() string {
	switch s {
	case Closed:
		return "CLOSED"
	case Open:
		return "OPEN"
	case HalfOpen:
		return "HALF_OPEN"
	}
	return fmt.Sprintf("State(%d)", int(s))
}

// Breaker guards calls to one dependency. It is safe for concurrent use.
type Breaker struct {
	threshold    int
	resetTimeout time.Duration
	now          func() time.Time

	mu       sync.Mutex
	state    State
	failures int       // consecutive failures while CLOSED
	openedAt time.Time // when the breaker last opened
}

// New returns a CLOSED breaker that opens after threshold consecutive
// failures and allows a trial call resetTimeout after opening. now is the
// clock (time.Now in production).
func New(threshold int, resetTimeout time.Duration, now func() time.Time) (*Breaker, error) {
	if threshold < 1 || resetTimeout < 0 || now == nil {
		return nil, fmt.Errorf("%w: threshold=%d resetTimeout=%v", ErrInvalidConfig, threshold, resetTimeout)
	}
	return &Breaker{threshold: threshold, resetTimeout: resetTimeout, now: now}, nil
}

// State returns the current state. Note that an OPEN breaker whose timeout
// has passed still reports OPEN: it only moves to HALF_OPEN when a call
// arrives, because a state change with no call would be unobservable anyway.
func (b *Breaker) State() State {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.state
}

// Call runs fn if the breaker allows it and records the outcome.
// It returns ErrOpen (fn not called) when rejected, otherwise fn's error.
//
// fn runs without the lock held, so a slow call does not block State() or
// other callers. While a half-open trial is in flight, other callers are
// rejected: only one request should probe a recovering service.
func (b *Breaker) Call(fn func() error) error {
	if err := b.before(); err != nil {
		return err
	}
	err := fn()
	b.after(err)
	return err
}

// before decides whether a call may proceed.
func (b *Breaker) before() error {
	b.mu.Lock()
	defer b.mu.Unlock()
	switch b.state {
	case Open:
		if b.now().Sub(b.openedAt) < b.resetTimeout {
			return ErrOpen
		}
		b.state = HalfOpen // this caller becomes the trial
	case HalfOpen:
		return ErrOpen // a trial is already running
	}
	return nil
}

// after records the result of a permitted call.
func (b *Breaker) after(err error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if err == nil {
		b.failures = 0
		b.state = Closed
		return
	}
	if b.state == HalfOpen {
		b.trip()
		return
	}
	b.failures++
	if b.failures >= b.threshold {
		b.trip()
	}
}

// trip opens the breaker now. The timeout is measured from this moment,
// so a failed trial waits a full resetTimeout before the next one.
func (b *Breaker) trip() {
	b.state = Open
	b.openedAt = b.now()
	b.failures = 0
}
