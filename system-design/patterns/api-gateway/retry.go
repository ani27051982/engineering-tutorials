// Retries: only for idempotent requests, with jittered exponential backoff,
// and under a retry budget so that retries can never multiply the load on
// an upstream that is already failing.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"math/rand/v2"
	"net/http"
	"sync"
	"time"
)

// IsIdempotent reports whether a request may be sent twice without a
// different effect. GET, HEAD, OPTIONS, PUT and DELETE are idempotent by
// definition (RFC 9110). POST and PATCH are not, unless the client sent an
// Idempotency-Key that the upstream uses to deduplicate.
func IsIdempotent(method string, h http.Header) bool {
	switch method {
	case http.MethodGet, http.MethodHead, http.MethodOptions, http.MethodPut, http.MethodDelete, http.MethodTrace:
		return true
	}
	return h != nil && h.Get("Idempotency-Key") != ""
}

// RetryableStatus reports whether a response status is worth a retry on
// another attempt: the gateway or upstream was unavailable, not the
// request itself wrong.
func RetryableStatus(code int) bool {
	return code == http.StatusBadGateway || code == http.StatusServiceUnavailable || code == http.StatusGatewayTimeout
}

// Backoff computes "full jitter" exponential backoff: a uniform random
// wait in [0, min(Cap, Base * 2^attempt)]. The jitter spreads retries from
// many clients so they do not arrive together.
type Backoff struct {
	Base, Cap time.Duration
	mu        sync.Mutex
	rng       *rand.Rand
}

// NewBackoff creates a backoff with a seeded random source.
func NewBackoff(base, cap time.Duration, seed uint64) *Backoff {
	return &Backoff{Base: base, Cap: cap, rng: rand.New(rand.NewPCG(seed, 0xb0ff))}
}

// Delay returns the wait before retry number attempt (1 for the first retry).
func (b *Backoff) Delay(attempt int) time.Duration {
	ceil := b.Base << (attempt - 1)
	if ceil > b.Cap || ceil <= 0 {
		ceil = b.Cap
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	return time.Duration(b.rng.Int64N(int64(ceil) + 1))
}

// RetryBudget allows retries only while they stay under Ratio of all
// requests: every request deposits Ratio tokens (up to Max) and every
// retry spends one. During a full outage that caps the extra load at
// (1 + Ratio) times, instead of (1 + Retries) times.
type RetryBudget struct {
	Ratio  float64
	Max    float64
	mu     sync.Mutex
	tokens float64
	denied int
}

// NewRetryBudget starts with Max/2 tokens so a quiet gateway can still
// retry its first failures.
func NewRetryBudget(ratio, max float64) *RetryBudget {
	return &RetryBudget{Ratio: ratio, Max: max, tokens: max / 2}
}

// Deposit records one request.
func (r *RetryBudget) Deposit() {
	if r == nil {
		return
	}
	r.mu.Lock()
	r.tokens += r.Ratio
	if r.tokens > r.Max {
		r.tokens = r.Max
	}
	r.mu.Unlock()
}

// Withdraw asks for one retry.
func (r *RetryBudget) Withdraw() bool {
	if r == nil {
		return true
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.tokens >= 1 {
		r.tokens--
		return true
	}
	r.denied++
	return false
}

// Denied returns the retries refused by the budget.
func (r *RetryBudget) Denied() int {
	if r == nil {
		return 0
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.denied
}
