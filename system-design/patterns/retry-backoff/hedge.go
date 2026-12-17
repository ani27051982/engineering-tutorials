// Hedged requests: if the first try has not answered by the time most
// requests have (the p95), send a second one and take whichever answers
// first ("The Tail at Scale", Dean and Barroso, 2013). It cuts the tail
// that a retry cannot (a retry waits for a failure; a hedge does not), at
// the price of extra load: hedging at the p95 sends about 5% more requests.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"errors"
	"sort"
	"sync"
	"time"
)

// LatencyTracker keeps the last N latencies and answers quantiles over
// them, so the hedge delay follows the service as it gets faster or slower.
type LatencyTracker struct {
	mu   sync.Mutex
	buf  []time.Duration
	next int
	full bool
}

// NewLatencyTracker keeps the last size samples (at least 1).
func NewLatencyTracker(size int) *LatencyTracker {
	if size < 1 {
		size = 1
	}
	return &LatencyTracker{buf: make([]time.Duration, size)}
}

// Observe records one latency.
func (t *LatencyTracker) Observe(d time.Duration) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.buf[t.next] = d
	t.next++
	if t.next == len(t.buf) {
		t.next, t.full = 0, true
	}
}

// Quantile returns the q-quantile (nearest rank) of the kept samples, and
// false when there are none yet.
func (t *LatencyTracker) Quantile(q float64) (time.Duration, bool) {
	t.mu.Lock()
	n := t.next
	if t.full {
		n = len(t.buf)
	}
	s := append([]time.Duration(nil), t.buf[:n]...)
	t.mu.Unlock()
	if len(s) == 0 {
		return 0, false
	}
	sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
	rank := int(q*float64(len(s)) + 0.999999)
	if rank < 1 {
		rank = 1
	}
	if rank > len(s) {
		rank = len(s)
	}
	return s[rank-1], true
}

// Hedger decides when to send the backup request.
type Hedger struct {
	Tracker  *LatencyTracker
	Quantile float64       // 0.95: hedge the slowest 5%
	MinDelay time.Duration // never hedge sooner (also used before any samples)
	// Budget caps hedges to a share of requests: when the service is slow
	// because it is overloaded, unbudgeted hedges add load exactly when it
	// hurts. Nil means no cap.
	Budget *Budget
}

// Delay is how long to wait for the first request before hedging.
func (h *Hedger) Delay() time.Duration {
	d, ok := time.Duration(0), false
	if h.Tracker != nil {
		d, ok = h.Tracker.Quantile(h.Quantile)
	}
	if !ok || d < h.MinDelay {
		d = h.MinDelay
	}
	return d
}

// HedgeResult says which request answered and how many were sent.
type HedgeResult struct {
	Winner int // 1 for the original, 2 for the hedge
	Sent   int
}

// ErrBothFailed is returned when the original and the hedge both failed.
var ErrBothFailed = errors.New("hedge: both requests failed")

// Do sends op(ctx, 1); if it has not finished after Delay, and the budget
// allows, it sends op(ctx, 2) too. The first success wins and the other
// request is cancelled through its context. The winner's latency is fed
// back into the tracker.
func Do[T any](ctx context.Context, h *Hedger, now func() time.Time, op func(ctx context.Context, which int) (T, error)) (T, HedgeResult, error) {
	if now == nil {
		now = time.Now
	}
	if h.Budget != nil {
		h.Budget.Deposit()
	}
	type answer struct {
		v     T
		err   error
		which int
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel() // cancels the loser
	results := make(chan answer, 2)
	start := now()
	launch := func(which int) {
		go func() {
			v, err := op(ctx, which)
			results <- answer{v, err, which}
		}()
	}
	launch(1)
	res := HedgeResult{Sent: 1}
	timer := time.NewTimer(h.Delay())
	defer timer.Stop()
	var zero T
	var lastErr error
	pending := 1
	for {
		select {
		case <-timer.C:
			if res.Sent == 1 && (h.Budget == nil || h.Budget.TryWithdraw(now())) {
				launch(2)
				res.Sent, pending = 2, pending+1
			}
		case a := <-results:
			pending--
			if a.err == nil {
				res.Winner = a.which
				if h.Tracker != nil {
					h.Tracker.Observe(now().Sub(start))
				}
				return a.v, res, nil
			}
			lastErr = a.err
			if pending == 0 {
				if res.Sent == 2 {
					return zero, res, errors.Join(ErrBothFailed, lastErr)
				}
				// The original failed before the hedge was sent: report its
				// error and let the retry policy decide; a hedge is not a retry.
				return zero, res, lastErr
			}
		case <-ctx.Done():
			return zero, res, ctx.Err()
		}
	}
}

// HedgedLatency is the latency a hedged request sees when the original
// would take primary and the hedge, sent after delay, would take backup,
// and whether the hedge was sent. The simulation uses it; Do behaves the
// same way over real requests.
func HedgedLatency(primary, backup, delay time.Duration) (time.Duration, bool) {
	if primary <= delay {
		return primary, false
	}
	if delay+backup < primary {
		return delay + backup, true
	}
	return primary, true
}
