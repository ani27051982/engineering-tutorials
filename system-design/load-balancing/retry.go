// Retries that cannot become a retry storm: a retry budget that caps
// retries to a share of requests, per-try timeouts, jittered exponential
// backoff, and retrying only requests that are safe to repeat.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math"
	"math/rand/v2"
	"net/http"
	"sync"
	"time"
)

// RetryBudget allows retries only up to a fixed share of requests, plus a
// small floor per second so that a quiet service can still retry.
//
// Why: with "3 attempts per request" and no budget, a backend tier that is
// failing because it is overloaded receives up to 3x its normal load from
// every caller, and each layer of a deep call stack multiplies it again
// (3 layers of 3 attempts is 27x). A budget of 20% means at most 1.2x the
// normal load, plus the floor of minPerSecond retries and one stored burst,
// however bad things get. On a quiet service the floor is the larger part: 5
// retries per second double the load of 5 requests per second. This is
// Finagle's RetryBudget
// (percentCanRetry + minRetriesPerSec); Envoy's retry_budget expresses the
// same idea as a share of active requests.
//
// Each original request deposits Ratio tokens (Deposit); each retry
// withdraws one (TryWithdraw). The balance is capped at Burst so a long
// quiet period cannot save up an unlimited retry burst.
type RetryBudget struct {
	mu           sync.Mutex
	ratio        int64 // milli-tokens deposited per request
	minPerSecond int
	burst        int64 // milli-tokens
	now          Clock
	balance      int64 // milli-tokens: integers, so 5 deposits of 0.2 make exactly 1 retry
	windowStart  time.Time
	minUsed      int
	denied       int
	allowed      int
}

// NewRetryBudget creates a budget. ratio is retries per request (0.2 = 20%);
// minPerSecond retries are always allowed per second; burst caps the
// stored balance (values below 1 become 10). A nil clock means time.Now.
func NewRetryBudget(ratio float64, minPerSecond int, burst float64, now Clock) *RetryBudget {
	if now == nil {
		now = time.Now
	}
	if burst < 1 {
		burst = 10
	}
	return &RetryBudget{ratio: int64(math.Round(ratio * 1000)), minPerSecond: minPerSecond, burst: int64(math.Round(burst * 1000)), now: now}
}

// Deposit records one original (non-retry) request.
func (r *RetryBudget) Deposit() {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.balance += r.ratio
	if r.balance > r.burst {
		r.balance = r.burst
	}
}

// TryWithdraw asks to retry once. It returns false when the budget is spent.
func (r *RetryBudget) TryWithdraw() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	now := r.now()
	if r.windowStart.IsZero() || now.Sub(r.windowStart) >= time.Second {
		r.windowStart, r.minUsed = now, 0
	}
	if r.minUsed < r.minPerSecond {
		r.minUsed++
		r.allowed++
		return true
	}
	if r.balance >= 1000 {
		r.balance -= 1000
		r.allowed++
		return true
	}
	r.denied++
	return false
}

// Stats returns how many retries were allowed and denied.
func (r *RetryBudget) Stats() (allowed, denied int) {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.allowed, r.denied
}

// Backoff returns the delay before retry number attempt (1 for the first
// retry) using "full jitter": a uniform draw in [0, min(max, base * 2^(attempt-1))].
// Full jitter spreads a crowd of clients that failed at the same moment, so
// they do not all come back at the same moment and fail again.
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
	return time.Duration(rng.Int64N(int64(ceiling) + 1))
}

// RetryPolicy configures retries in the Proxy. A nil policy means a single
// attempt, the original behaviour.
type RetryPolicy struct {
	// MaxAttempts counts the first try too (3 = one try and two retries).
	MaxAttempts int
	// PerTryTimeout is how long a backend may keep one try waiting for its
	// response headers; a slow backend costs one try, not the whole request.
	// It pauses while the proxy waits for the client to send its body, and it
	// ends when the headers arrive: from then on the answer goes to the
	// client and can no longer be retried, so a long download or stream is
	// not cut. A backend that stalls in the middle of a body is not covered.
	// 0 means no per-try timeout.
	PerTryTimeout time.Duration
	// Budget caps retries to a share of requests. Nil means unlimited,
	// which is the retry-storm configuration and is here only to compare.
	Budget *RetryBudget
	// BackoffBase and BackoffMax shape the jittered backoff between tries.
	BackoffBase, BackoffMax time.Duration
	// RetryOn decides which statuses are retried. Nil retries 502, 503
	// and 504; transport errors and per-try timeouts are always retried.
	RetryOn func(status int) bool
	// MaxBodyBytes is the largest request body buffered for replay
	// (default 1 MiB). Larger bodies are sent once, never retried.
	MaxBodyBytes int64
	// Sleep waits between tries. Nil means a real timer; tests inject a
	// no-op to stay fast.
	Sleep func(time.Duration)
	// Rand drives the backoff jitter (nil: a random seed).
	Rand *rand.Rand
}

func (rp *RetryPolicy) retryOn(status int) bool {
	if rp.RetryOn != nil {
		return rp.RetryOn(status)
	}
	return status == http.StatusBadGateway || status == http.StatusServiceUnavailable || status == http.StatusGatewayTimeout
}

// Idempotent reports whether a request may be sent twice without harm:
// the HTTP methods defined as idempotent, or any request that carries an
// Idempotency-Key header (the server deduplicates it). A plain POST is
// never retried: the first try may have charged the card before it failed.
func Idempotent(r *http.Request) bool {
	switch r.Method {
	case http.MethodGet, http.MethodHead, http.MethodOptions, http.MethodTrace, http.MethodPut, http.MethodDelete:
		return true
	}
	return r.Header.Get("Idempotency-Key") != ""
}
