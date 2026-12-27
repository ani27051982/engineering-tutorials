// Package retry shows the Retry pattern with exponential backoff: a failed
// call is tried again after a delay that grows by a multiplier each time and
// is capped, so a briefly unavailable service gets breathing room instead of
// a stampede.
//
//	delay before retry i (0-based) = min(BaseDelay * Multiplier^i, MaxDelay)
//
// There is no sleep after the last attempt: waiting and then giving up helps
// nobody. Sleeping is injected so tests record delays instead of waiting,
// and an optional jitter hook (default: none) can spread retries of many
// clients apart. Behaviour matches fixtures/regression/retry.json.
//
// Author: Animesh Kumar Dubey
package retry

import (
	"errors"
	"fmt"
	"time"
)

// Sentinel errors.
var (
	// ErrExhausted wraps the last error when every attempt failed.
	ErrExhausted = errors.New("retry: attempts exhausted")
	// ErrInvalidPolicy is returned for a policy that cannot work.
	ErrInvalidPolicy = errors.New("retry: invalid policy")
)

// Policy configures retries. The zero value is invalid; set at least
// MaxAttempts and Multiplier.
type Policy struct {
	// MaxAttempts is the total number of calls, including the first (>= 1).
	MaxAttempts int
	// BaseDelay is the wait before the first retry (>= 0).
	BaseDelay time.Duration
	// Multiplier grows the delay after each retry (>= 1). It is an integer
	// to keep delays exact; 2 is the classic choice.
	Multiplier int
	// MaxDelay caps any single delay (>= 0).
	MaxDelay time.Duration
	// Sleep waits between attempts. nil means time.Sleep.
	Sleep func(time.Duration)
	// Jitter, if set, transforms each computed delay (e.g. full jitter:
	// a random value in [0, d]). Negative results are treated as 0.
	Jitter func(time.Duration) time.Duration
	// Retryable decides whether an error is worth retrying. nil means
	// every error is. Return false for errors a retry cannot fix (bad
	// input, an open circuit breaker) so they fail fast.
	Retryable func(error) bool
}

// Validate reports whether the policy is usable.
func (p Policy) Validate() error {
	if p.MaxAttempts < 1 || p.Multiplier < 1 || p.BaseDelay < 0 || p.MaxDelay < 0 {
		return fmt.Errorf("%w: %+v", ErrInvalidPolicy, p)
	}
	return nil
}

// Delay returns the backoff before retry number i (0-based), before jitter.
//
// It multiplies step by step and stops at the cap instead of computing
// Multiplier^i directly; Multiplier^i overflows int64 quickly (2^63) and a
// wrapped-around negative delay would mean "retry immediately, forever".
func (p Policy) Delay(i int) time.Duration {
	d := p.BaseDelay
	for range i {
		// Compare before multiplying: MaxDelay may be close to math.MaxInt64.
		if d > p.MaxDelay/time.Duration(p.Multiplier) {
			return p.MaxDelay
		}
		d *= time.Duration(p.Multiplier)
	}
	return min(d, p.MaxDelay)
}

// Do calls fn until it succeeds, an error is not retryable, or MaxAttempts
// calls have been made. fn receives the 1-based attempt number. Do returns
// how many attempts were made and:
//   - nil on success;
//   - the error itself when it is not retryable;
//   - an error matching both ErrExhausted and the last error otherwise.
func (p Policy) Do(fn func(attempt int) error) (int, error) {
	if err := p.Validate(); err != nil {
		return 0, err
	}
	sleep := p.Sleep
	if sleep == nil {
		sleep = time.Sleep
	}
	var last error
	for attempt := 1; attempt <= p.MaxAttempts; attempt++ {
		last = fn(attempt)
		if last == nil {
			return attempt, nil
		}
		if p.Retryable != nil && !p.Retryable(last) {
			return attempt, last
		}
		if attempt == p.MaxAttempts {
			break // no sleep after the final attempt
		}
		d := p.Delay(attempt - 1)
		if p.Jitter != nil {
			d = max(p.Jitter(d), 0)
		}
		sleep(d)
	}
	// Two %w verbs (Go 1.20+): errors.Is matches ErrExhausted and the cause.
	return p.MaxAttempts, fmt.Errorf("%w after %d attempts: %w", ErrExhausted, p.MaxAttempts, last)
}
