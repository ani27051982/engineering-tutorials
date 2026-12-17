// A retry policy: attempts, backoff, deadlines, per-try timeouts, a budget
// and the server's push-back, combined in one decision function.
//
// Next is pure (it takes the time as an argument), so the same code drives
// the real HTTP client (Do) and the virtual-clock simulation.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"fmt"
	"time"
)

// Policy configures retries. The zero value makes one attempt and never
// retries.
type Policy struct {
	// MaxAttempts counts the first try too (3 = one try and two retries).
	MaxAttempts int
	// Backoff shapes the wait between tries (nil: Immediate).
	Backoff Backoff
	// PerTryTimeout bounds each attempt (0: only the overall deadline).
	// A hung server then costs one try, not the whole deadline.
	PerTryTimeout time.Duration
	// Budget caps retries to a share of requests (nil: unlimited, which is
	// the retry-storm configuration).
	Budget *Budget
	// MaxRetryAfter is the longest Retry-After the client waits for; a
	// longer one ends the request at once (0: 30 s).
	MaxRetryAfter time.Duration
	// Rand drives the jitter (nil: a fixed seed; see DefaultRand).
	Rand Rand
	// Now and Sleep are the clock (nil: time.Now and a real timer). Tests
	// inject fakes to stay fast and deterministic.
	Now   func() time.Time
	Sleep func(ctx context.Context, d time.Duration) error
}

// Decision is what Next decided after one attempt.
type Decision struct {
	Retry  bool
	Delay  time.Duration
	Reason string // the verdict's reason when retrying; why it stopped otherwise
}

// Stop reasons that do not come from Classify.
const (
	StopMaxAttempts   = "max_attempts"
	StopDeadline      = "deadline"
	StopBudget        = "budget_exhausted"
	StopRetryAfter    = "retry_after_too_long"
	StopPushback      = "pushback"
	StopOK            = "ok"
	defaultRetryAfter = 30 * time.Second
)

// Next decides whether to retry after attempt number attempt (1-based)
// ended with verdict v at time now. prev is the previous delay (0 after
// the first attempt) and deadline the request's overall deadline (zero:
// none). A retry withdraws a token from the budget, so call Next once per
// attempt.
func (p *Policy) Next(attempt int, v Verdict, prev time.Duration, now, deadline time.Time) Decision {
	if !v.Retry {
		if v.Pushback {
			return Decision{Reason: StopPushback}
		}
		return Decision{Reason: v.Reason}
	}
	if attempt >= p.maxAttempts() {
		return Decision{Reason: StopMaxAttempts}
	}
	delay := time.Duration(0)
	if p.Backoff != nil {
		delay = p.Backoff.Delay(attempt, prev, p.rand())
	}
	if v.RetryAfter > 0 {
		limit := p.MaxRetryAfter
		if limit <= 0 {
			limit = defaultRetryAfter
		}
		if v.RetryAfter > limit {
			return Decision{Reason: StopRetryAfter}
		}
		if v.RetryAfter > delay {
			delay = v.RetryAfter
		}
	}
	// Starting an attempt that cannot finish before the deadline only adds
	// load: give up now and tell the caller.
	if !deadline.IsZero() && !now.Add(delay).Before(deadline) {
		return Decision{Reason: StopDeadline}
	}
	if p.Budget != nil && !p.Budget.TryWithdraw(now) {
		return Decision{Reason: StopBudget}
	}
	return Decision{Retry: true, Delay: delay, Reason: v.Reason}
}

// TryTimeout is the timeout for an attempt starting at now: the per-try
// timeout, shortened to what is left of the deadline.
func (p *Policy) TryTimeout(now, deadline time.Time) time.Duration {
	t := p.PerTryTimeout
	if !deadline.IsZero() {
		left := deadline.Sub(now)
		if t <= 0 || left < t {
			t = left
		}
	}
	return t
}

func (p *Policy) maxAttempts() int {
	if p.MaxAttempts < 1 {
		return 1
	}
	return p.MaxAttempts
}

// DefaultRand is the jitter source of policies with no Rand: a fixed seed,
// shared and locked.
var DefaultRand Rand = NewLockedRand(newPCG(20260101, 42))

func (p *Policy) rand() Rand {
	if p.Rand != nil {
		return p.Rand
	}
	return DefaultRand
}

func (p *Policy) now() time.Time {
	if p.Now != nil {
		return p.Now()
	}
	return time.Now()
}

func (p *Policy) sleep(ctx context.Context, d time.Duration) error {
	if p.Sleep != nil {
		return p.Sleep(ctx, d)
	}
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

// Result describes a whole call: every attempt and why it stopped.
type Result struct {
	Attempts   int
	Last       Attempt
	Verdicts   []Verdict       // one per attempt
	Delays     []time.Duration // one per retry
	StopReason string          // StopOK on success
	Elapsed    time.Duration
}

// Retries returns the number of retries (attempts after the first).
func (r Result) Retries() int { return len(r.Delays) }

// Do runs op until it succeeds, fails in a way that is not retryable, or
// the policy, the budget or ctx's deadline stops it. idempotent says
// whether op may be repeated (see Idempotent). op gets a context bounded
// by the per-try timeout and the attempt number (1-based).
func (p *Policy) Do(ctx context.Context, idempotent bool, op func(ctx context.Context, attempt int) Attempt) Result {
	start := p.now()
	deadline, _ := ctx.Deadline()
	if p.Budget != nil {
		p.Budget.Deposit()
	}
	var res Result
	prev := time.Duration(0)
	for attempt := 1; ; attempt++ {
		a := p.try(ctx, attempt, deadline, op)
		res.Attempts, res.Last = attempt, a
		now := p.now()
		var v Verdict
		if ctx.Err() != nil {
			v = Verdict{Reason: StopDeadline}
			if ctx.Err() == context.Canceled {
				v.Reason = "canceled"
			}
		} else {
			v = Classify(idempotent, a, now)
		}
		res.Verdicts = append(res.Verdicts, v)
		if a.Err == nil && a.Status < 400 {
			res.StopReason = StopOK
			break
		}
		d := p.Next(attempt, v, prev, now, deadline)
		if !d.Retry {
			res.StopReason = d.Reason
			break
		}
		if err := p.sleep(ctx, d.Delay); err != nil {
			res.StopReason = StopDeadline
			break
		}
		res.Delays = append(res.Delays, d.Delay)
		prev = d.Delay
	}
	res.Elapsed = p.now().Sub(start)
	return res
}

func (p *Policy) try(ctx context.Context, attempt int, deadline time.Time, op func(context.Context, int) Attempt) Attempt {
	t := p.TryTimeout(p.now(), deadline)
	if t <= 0 && !deadline.IsZero() {
		return Attempt{Err: context.DeadlineExceeded}
	}
	tryCtx, cancel := ctx, context.CancelFunc(func() {})
	if p.PerTryTimeout > 0 {
		tryCtx, cancel = context.WithTimeout(ctx, t)
	}
	defer cancel()
	a := op(tryCtx, attempt)
	if a.Err != nil && tryCtx.Err() == context.DeadlineExceeded && ctx.Err() == nil {
		a.Err = fmt.Errorf("%w: %v", ErrPerTryTimeout, a.Err)
	}
	return a
}
