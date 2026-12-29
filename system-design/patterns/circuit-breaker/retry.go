// Timeouts, retries and the breaker, combined in the right order: a retry
// loop outside, the breaker around every single attempt, a per-attempt
// timeout inside, and a retry budget so retries can neither multiply the
// load on a failing dependency nor keep the breaker from opening.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"context"
	"errors"
	"math"
	"math/rand/v2"
	"net/http"
	"sync"
	"time"
)

// RetryBudget allows retries only up to a share of requests, plus a small
// floor per second, the idea of Finagle's RetryBudget and Envoy's
// retry_budget.
//
// Without it, "3 attempts per request" sends a failing dependency 3x its
// normal load from every caller, and a stack of 3 services that each retry
// 3 times sends 27x. With a 10% budget the load is at most 1.1x, plus the
// floor per second.
//
// Each original request deposits Ratio tokens; each retry withdraws one.
// Tokens are kept in thousandths so that ten deposits of 0.1 make exactly
// one retry, and the balance is capped so a quiet hour cannot save up a
// burst of thousands of retries.
type RetryBudget struct {
	mu           sync.Mutex
	ratio        int64
	minPerSecond int
	burst        int64
	clock        Clock
	balance      int64
	windowStart  time.Time
	minUsed      int
	allowed      int
	denied       int
}

// NewRetryBudget creates a budget: ratio retries per request (0.1 = 10%),
// minPerSecond retries always allowed per second, burst the most tokens
// kept (below 1 means 10). A nil clock means the wall clock.
func NewRetryBudget(ratio float64, minPerSecond int, burst float64, clock Clock) *RetryBudget {
	if burst < 1 {
		burst = 10
	}
	return &RetryBudget{ratio: int64(math.Round(ratio * 1000)), minPerSecond: minPerSecond,
		burst: int64(math.Round(burst * 1000)), clock: clockOrReal(clock)}
}

// Deposit records one original request.
func (r *RetryBudget) Deposit() {
	r.mu.Lock()
	r.balance += r.ratio
	if r.balance > r.burst {
		r.balance = r.burst
	}
	r.mu.Unlock()
}

// TryWithdraw asks for one retry and reports whether it is allowed.
func (r *RetryBudget) TryWithdraw() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	now := r.clock.Now()
	if r.windowStart.IsZero() || now.Sub(r.windowStart) >= time.Second {
		r.windowStart, r.minUsed = now, 0
	}
	switch {
	case r.minUsed < r.minPerSecond:
		r.minUsed++
	case r.balance >= 1000:
		r.balance -= 1000
	default:
		r.denied++
		return false
	}
	r.allowed++
	return true
}

// Stats returns how many retries were allowed and denied.
func (r *RetryBudget) Stats() (allowed, denied int) {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.allowed, r.denied
}

// Backoff returns the wait before retry number attempt (1 for the first
// retry) with "full jitter": uniform in [0, min(max, base x 2^(attempt-1))].
// Callers that failed together then retry at different moments.
func Backoff(attempt int, base, max time.Duration, rng *rand.Rand) time.Duration {
	if attempt < 1 || base <= 0 {
		return 0
	}
	if max <= 0 {
		max = base << 10
	}
	ceiling := base
	for i := 1; i < attempt && ceiling < max; i++ {
		ceiling *= 2
	}
	if ceiling > max {
		ceiling = max
	}
	if rng == nil {
		return ceiling
	}
	return time.Duration(rng.Int64N(int64(ceiling) + 1))
}

// RetryPolicy configures retries.
type RetryPolicy struct {
	// MaxAttempts counts the first try (3 = one try and two retries).
	MaxAttempts int
	BaseBackoff time.Duration
	MaxBackoff  time.Duration
	// Budget limits retries to a share of requests; nil means unlimited
	// (do not do that in production).
	Budget *RetryBudget
	// Retryable says whether an error is worth retrying; nil means
	// DefaultRetryable. A breaker rejection is never retried.
	Retryable func(error) bool

	mu  sync.Mutex
	rng *rand.Rand
}

// NewRetryPolicy creates a policy with a seeded jitter source.
func NewRetryPolicy(maxAttempts int, base, max time.Duration, budget *RetryBudget, seed uint64) *RetryPolicy {
	return &RetryPolicy{MaxAttempts: maxAttempts, BaseBackoff: base, MaxBackoff: max, Budget: budget,
		rng: rand.New(rand.NewPCG(seed, 0x9e3779b97f4a7c15))}
}

// DefaultRetryable retries failures that may succeed on a second try:
// anything the breaker counts as a failure, except a rejection by the
// breaker itself (retrying an open breaker only burns the budget and the
// caller's time) and 429 Too Many Requests: the dependency asked for less
// traffic, and a retry some milliseconds later is more. (Caller.Do also stops
// when the caller's own context is done, so only per-attempt timeouts are
// retried.)
func DefaultRetryable(err error) bool {
	if err == nil || IsRejected(err) {
		return false
	}
	var se *StatusError
	if errors.As(err, &se) && se.Code == http.StatusTooManyRequests {
		return false
	}
	return DefaultIsFailure(err)
}

func (p *RetryPolicy) backoff(attempt int) time.Duration {
	p.mu.Lock()
	defer p.mu.Unlock()
	return Backoff(attempt, p.BaseBackoff, p.MaxBackoff, p.rng)
}

// RetryOutcome counts retry decisions for metrics.
type RetryOutcome string

// Retry outcomes.
const (
	RetryDone            RetryOutcome = "retried"
	RetryBudgetExhausted RetryOutcome = "budget_exhausted"
	RetryNotRetryable    RetryOutcome = "not_retryable"
	RetryAttemptsUsed    RetryOutcome = "attempts_exhausted"
)

// Caller runs calls through a breaker group with retries and timeouts:
//
//	for each attempt:            (retry loop, outermost)
//	    breaker.Acquire()        (one breaker decision per attempt)
//	    call with a timeout      (per-attempt deadline, innermost)
//	    permit.Done(err)         (every attempt is counted by the breaker)
//	    retry only if retryable, attempts left and the budget allows
//
// Putting the breaker inside the retry loop matters: if the breaker wraps
// the whole loop it sees one outcome per request, a dependency failing 60%
// of attempts looks like 22% failed requests (0.6^3) and the breaker
// never opens while the retries triple the load.
type Caller struct {
	Breakers *Group
	Retry    *RetryPolicy // nil: one attempt
	// Timeout is the per-attempt deadline (0: none). Keep it above the
	// breaker's SlowCallDuration so slow calls are seen before they time out.
	Timeout time.Duration
	// Sleep waits between attempts; nil means a real, context-aware sleep.
	Sleep func(ctx context.Context, d time.Duration) error
	// OnRetry is called with every retry decision (for metrics).
	OnRetry func(RetryOutcome)
}

// Result describes one Do call.
type Result struct {
	Attempts int
	Rejected bool // the last attempt was rejected by the breaker
	State    State
}

// Do calls fn under the breaker for key, retrying as configured.
func (c *Caller) Do(ctx context.Context, key string, fn func(ctx context.Context) error) (Result, error) {
	maxAttempts := 1
	retryable := DefaultRetryable
	if c.Retry != nil {
		if c.Retry.MaxAttempts > 1 {
			maxAttempts = c.Retry.MaxAttempts
		}
		if c.Retry.Retryable != nil {
			retryable = c.Retry.Retryable
		}
		if c.Retry.Budget != nil {
			c.Retry.Budget.Deposit()
		}
	}
	var res Result
	var err error
	for attempt := 1; ; attempt++ {
		b := c.Breakers.Get(key)
		res.Attempts = attempt
		var permit *Permit
		permit, err = b.Acquire()
		if err != nil {
			res.Rejected = true
			res.State = b.State()
			return res, err
		}
		err = c.attempt(ctx, permit, fn)
		res.State = b.State()
		if err == nil {
			return res, nil
		}
		if ctx.Err() != nil {
			return res, err
		}
		if !retryable(err) {
			c.note(RetryNotRetryable)
			return res, err
		}
		if attempt >= maxAttempts {
			if maxAttempts > 1 {
				c.note(RetryAttemptsUsed)
			}
			return res, err
		}
		if c.Retry.Budget != nil && !c.Retry.Budget.TryWithdraw() {
			c.note(RetryBudgetExhausted)
			return res, err
		}
		c.note(RetryDone)
		if serr := c.sleep(ctx, c.Retry.backoff(attempt)); serr != nil {
			return res, err
		}
	}
}

// attempt makes one permitted call and records its outcome, also when fn
// panics (as Breaker.Execute does): a half-open probe slot is never leaked.
func (c *Caller) attempt(ctx context.Context, permit *Permit, fn func(ctx context.Context) error) error {
	finished := false
	defer func() {
		if !finished {
			permit.Done(errAbandoned)
		}
	}()
	if c.Timeout > 0 {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, c.Timeout)
		defer cancel()
	}
	err := fn(ctx)
	finished = true
	permit.Done(err)
	return err
}

func (c *Caller) note(o RetryOutcome) {
	if c.OnRetry != nil {
		c.OnRetry(o)
	}
}

func (c *Caller) sleep(ctx context.Context, d time.Duration) error {
	if c.Sleep != nil {
		return c.Sleep(ctx, d)
	}
	if d <= 0 {
		return ctx.Err()
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}
