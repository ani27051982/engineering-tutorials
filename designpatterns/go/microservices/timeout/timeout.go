// Package timeout shows the Timeout pattern: never wait longer than the
// answer is worth.
//
//   - Per-call timeout (TimeLimiter): a downstream call gets at most a
//     timeout; after that the caller stops waiting (ErrCallTimeout).
//   - Deadline propagation (Deadline): the whole request has a budget; each
//     call is given only what is left of it, and once nothing is left no
//     further call is made (ErrDeadlineExceeded). Without this, three calls
//     with a 1 s timeout each could keep a 1 s request busy for three seconds.
//
// A Downstream receives its timeout and promises not to take longer (a real
// one passes it on as a context deadline). SimulatedDownstream is the
// in-process stand-in: it "takes" a known time on a ManualClock. Behaviour
// matches fixtures/regression/timeout.json.
//
// Real Go code would carry the deadline in a context.Context; this lesson
// keeps the clock explicit so every step is deterministic and visible.
//
// Author: Animesh Kumar Dubey
package timeout

import (
	"errors"
	"fmt"
	"time"
)

// Sentinel errors.
var (
	// ErrCallTimeout means a call did not answer within its timeout.
	ErrCallTimeout = errors.New("timeout: call timed out")
	// ErrDeadlineExceeded means the request budget was spent, so the call
	// was not made.
	ErrDeadlineExceeded = errors.New("timeout: request deadline exceeded")
	// ErrInvalidTimeout is returned for a timeout below 1 ms, a negative
	// budget or a negative simulated duration.
	ErrInvalidTimeout = errors.New("timeout: invalid duration")
)

// Downstream is one call to another service, given its timeout.
type Downstream func(timeout time.Duration) error

// ManualClock is a clock moved by hand. Pass c.Now wherever a clock is expected.
type ManualClock struct{ t time.Time }

// NewManualClock returns a clock at the given Unix millisecond.
func NewManualClock(startMS int64) *ManualClock { return &ManualClock{t: time.UnixMilli(startMS)} }

// Now returns the current time.
func (c *ManualClock) Now() time.Time { return c.t }

// Advance moves time forward by d.
func (c *ManualClock) Advance(d time.Duration) { c.t = c.t.Add(d) }

// SimulatedDownstream is a fake network call that takes Duration on Clock.
type SimulatedDownstream struct {
	// Clock is the simulation clock the call advances.
	Clock *ManualClock
	// Duration is how long the call takes.
	Duration time.Duration
	// Calls counts how often Call ran.
	Calls int
}

// Call takes min(Duration, timeout) of simulated time. Past the timeout the
// caller stopped waiting: the clock moves only by timeout and ErrCallTimeout
// is returned.
func (s *SimulatedDownstream) Call(timeout time.Duration) error {
	s.Calls++
	if s.Duration < 0 {
		return fmt.Errorf("%w: duration %v", ErrInvalidTimeout, s.Duration)
	}
	if s.Duration > timeout {
		s.Clock.Advance(timeout)
		return fmt.Errorf("%w: no answer within %v", ErrCallTimeout, timeout)
	}
	s.Clock.Advance(s.Duration)
	return nil
}

// TimeLimiter runs one downstream call with a timeout and enforces it
// afterwards.
type TimeLimiter struct{ now func() time.Time }

// NewTimeLimiter returns a limiter that measures calls with now.
func NewTimeLimiter(now func() time.Time) TimeLimiter { return TimeLimiter{now: now} }

// Call runs d with timeout (>= 1 ms). A downstream that returns after its
// timeout broke its promise: its result is discarded and ErrCallTimeout is
// returned. Finishing exactly at the timeout is in time.
func (l TimeLimiter) Call(timeout time.Duration, d Downstream) error {
	if timeout < time.Millisecond {
		return fmt.Errorf("%w: timeout %v", ErrInvalidTimeout, timeout)
	}
	started := l.now()
	err := d(timeout)
	if elapsed := l.now().Sub(started); elapsed > timeout {
		return fmt.Errorf("%w: answered after %v, timeout was %v", ErrCallTimeout, elapsed, timeout)
	}
	return err
}

// Deadline is a request budget that starts when it is created.
type Deadline struct {
	now       func() time.Time
	expiresAt time.Time
}

// NewDeadline starts a budget now.
func NewDeadline(now func() time.Time, budget time.Duration) (*Deadline, error) {
	if budget < 0 {
		return nil, fmt.Errorf("%w: budget %v", ErrInvalidTimeout, budget)
	}
	return &Deadline{now: now, expiresAt: now().Add(budget)}, nil
}

// Remaining returns the budget left in whole milliseconds, never negative.
// Less than a millisecond is too short for a call and counts as nothing left.
func (d *Deadline) Remaining() time.Duration {
	return max(0, d.expiresAt.Sub(d.now()).Truncate(time.Millisecond))
}

// IsExpired reports whether nothing is left.
func (d *Deadline) IsExpired() bool { return d.Remaining() == 0 }

// Call runs ds with the remaining budget as its timeout.
func (d *Deadline) Call(ds Downstream) error { return d.call(ds, 0) }

// CallWithTimeout runs ds with min(remaining budget, timeout) as its timeout;
// timeout must be at least 1 ms.
func (d *Deadline) CallWithTimeout(ds Downstream, timeout time.Duration) error {
	if timeout < time.Millisecond {
		return fmt.Errorf("%w: timeout %v", ErrInvalidTimeout, timeout)
	}
	return d.call(ds, timeout)
}

// call: perCall 0 means "no per-call cap".
func (d *Deadline) call(ds Downstream, perCall time.Duration) error {
	remaining := d.Remaining()
	if remaining == 0 {
		return ErrDeadlineExceeded
	}
	limit := remaining
	if perCall > 0 {
		limit = min(remaining, perCall)
	}
	return NewTimeLimiter(d.now).Call(limit, ds)
}
