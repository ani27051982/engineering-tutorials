// Client-side adaptive throttling, as described in Google's Site
// Reliability Engineering book (chapter "Handling Overload"): each client
// remembers, over a sliding window, how many requests it attempted and how
// many the backend accepted, and rejects new requests locally with
// probability
//
//	max(0, (requests - K x accepts) / (requests + 1))
//
// While the backend accepts everything the probability is 0. When the
// backend rejects most requests, the client stops sending the doomed ones
// itself, so the backend spends its capacity on work instead of on 503s.
// K = 2 lets about twice as many requests through as the backend accepts:
// the backend still sees enough traffic to show when it recovers.
//
// One change from the plain description: a sent request is counted when its
// answer arrives (Done), not when it leaves. Counted on the way out, every
// request still in flight looks like one the backend did not accept: 32
// callers starting at once would see 32 requests and 0 accepts, a
// rejection probability of 97%, and the client would throttle itself to a
// standstill against a healthy backend (TestRegression_InFlightRequestsDoNotLookRejectedAtStartup).
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"math"
	"math/rand/v2"
	"sync"
	"time"
)

// Throttle is one client's adaptive throttle. Safe for concurrent use.
type Throttle struct {
	k       float64
	bucket  time.Duration
	clock   Clock
	mu      sync.Mutex
	rng     *rand.Rand
	reqs    []float64
	accs    []float64
	current int64 // index of the newest bucket (time / bucket)
	local   uint64
}

// NewThrottle builds a throttle with multiplier k over window (split into
// buckets parts). The SRE book uses k = 2 and a 2-minute window. seed makes
// the random rejections repeatable.
func NewThrottle(k float64, window time.Duration, buckets int, clock Clock, seed uint64) *Throttle {
	if buckets < 1 {
		buckets = 1
	}
	return &Throttle{k: k, bucket: window / time.Duration(buckets), clock: clockOrReal(clock),
		rng: rand.New(rand.NewPCG(seed, seed^0x9e3779b97f4a7c15)), reqs: make([]float64, buckets),
		accs: make([]float64, buckets), current: -1}
}

// roll moves the window to now, clearing buckets that fell out of it.
func (t *Throttle) roll() {
	idx := t.clock.Now().Sub(Epoch).Nanoseconds() / t.bucket.Nanoseconds()
	if t.current < 0 {
		t.current = idx
		return
	}
	n := int64(len(t.reqs))
	if idx-t.current >= n {
		for i := range t.reqs {
			t.reqs[i], t.accs[i] = 0, 0
		}
	} else {
		for i := t.current + 1; i <= idx; i++ {
			j := ((i % n) + n) % n
			t.reqs[j], t.accs[j] = 0, 0
		}
	}
	if idx > t.current {
		t.current = idx
	}
}

func (t *Throttle) slot() int {
	n := int64(len(t.reqs))
	return int(((t.current % n) + n) % n)
}

func (t *Throttle) sums() (req, acc float64) {
	for i := range t.reqs {
		req += t.reqs[i]
		acc += t.accs[i]
	}
	return req, acc
}

// Probability returns the current local rejection probability.
func (t *Throttle) Probability() float64 {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.roll()
	req, acc := t.sums()
	return rejectProbability(req, acc, t.k)
}

func rejectProbability(req, acc, k float64) float64 {
	return math.Max(0, (req-k*acc)/(req+1))
}

// Allow is called before sending a request. It returns false if the client
// should fail the request locally without sending it; such a request is
// counted at once (it was attempted and not accepted). A request that is
// sent must be reported with Done when its answer arrives.
func (t *Throttle) Allow() bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.roll()
	req, acc := t.sums()
	p := rejectProbability(req, acc, t.k)
	if p > 0 && t.rng.Float64() < p {
		t.reqs[t.slot()]++
		t.local++
		return false
	}
	return true
}

// Done records the answer to a sent request: accepted is true for any
// answer that is not an overload rejection (a 404 counts, a 503 or a
// timeout does not).
func (t *Throttle) Done(accepted bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.roll()
	t.reqs[t.slot()]++
	if accepted {
		t.accs[t.slot()]++
	}
}

// Totals returns the requests and accepts in the window and the number of
// requests rejected locally since the start.
func (t *Throttle) Totals() (requests, accepts float64, localRejects uint64) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.roll()
	r, a := t.sums()
	return r, a, t.local
}

// RetryBudget caps retries to a ratio of first attempts (the token bucket
// used by Finagle and similar to gRPC's retry throttling): every first
// attempt deposits Ratio tokens, every retry withdraws one, and the bucket
// holds at most Max. With Ratio 0.1, retries add at most about 10% to the
// load however bad the backend gets, instead of the 3x of "retry twice".
// Safe for concurrent use.
type RetryBudget struct {
	ratio, max float64
	mu         sync.Mutex
	tokens     float64
	denied     uint64
	granted    uint64
}

// NewRetryBudget starts a full budget.
func NewRetryBudget(ratio, max float64) *RetryBudget {
	return &RetryBudget{ratio: ratio, max: max, tokens: max}
}

// OnFirstAttempt deposits the per-request share.
func (b *RetryBudget) OnFirstAttempt() {
	b.mu.Lock()
	b.tokens = math.Min(b.max, b.tokens+b.ratio)
	b.mu.Unlock()
}

// TryRetry withdraws one token if there is one.
func (b *RetryBudget) TryRetry() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	// 1e-9 absorbs float error: ten deposits of 0.1 add up to 0.9999999999999999.
	if b.tokens >= 1-1e-9 {
		b.tokens = math.Max(0, b.tokens-1)
		b.granted++
		return true
	}
	b.denied++
	return false
}

// Stats returns the tokens left, retries granted and retries denied.
func (b *RetryBudget) Stats() (tokens float64, granted, denied uint64) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.tokens, b.granted, b.denied
}
