// Retry budgets: retries limited to a share of requests, so over time retries
// multiply the load on a failing server by at most 1 + ratio, plus the
// saved tokens (once) and the floor of minPerSecond retries a second.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"math"
	"sort"
	"sync"
	"time"
)

// Budget is a token bucket for retries. Every original request deposits
// ratio tokens (0.1 = retries may add at most 10% to the load), every retry
// withdraws one, and the balance is capped so that a long quiet period
// cannot save up a large burst. A small floor of retries per second keeps a
// quiet client able to retry at all; it comes on top of the ratio, so at a
// low request rate the share of retries can be far above it. This is Finagle's RetryBudget
// (percentCanRetry plus minRetriesPerSec); gRPC's retry throttling and
// Envoy's retry_budget express the same idea.
//
// Balances are kept in milli-tokens (integers), so ten deposits of 0.1 make
// exactly one retry, with no float drift.
type Budget struct {
	mu           sync.Mutex
	ratio        int64 // milli-tokens per deposit
	capacity     int64 // milli-tokens
	minPerSecond int
	balance      int64
	window       time.Time
	minUsed      int
	allowed      int64
	denied       int64
}

// NewBudget creates an empty budget. ratio is retries per request, cap the
// largest balance in tokens (values below 1 become 1), minPerSecond the
// retries always allowed per second.
func NewBudget(ratio, cap float64, minPerSecond int) *Budget {
	if cap < 1 {
		cap = 1
	}
	return &Budget{
		ratio:        int64(math.Round(ratio * 1000)),
		capacity:     int64(math.Round(cap * 1000)),
		minPerSecond: minPerSecond,
	}
}

// Deposit records one original (not retried) request.
func (b *Budget) Deposit() {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.balance += b.ratio
	if b.balance > b.capacity {
		b.balance = b.capacity
	}
}

// TryWithdraw asks for one retry at time now and reports whether it is
// allowed.
func (b *Budget) TryWithdraw(now time.Time) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	// Concurrent callers read their clocks before they get the lock, so now
	// can be a little before the window's start: that is still this window.
	// Only a clock set back by a second or more starts a new one.
	if age := now.Sub(b.window); b.window.IsZero() || age >= time.Second || age <= -time.Second {
		b.window, b.minUsed = now, 0
	}
	if b.minUsed < b.minPerSecond {
		b.minUsed++
		b.allowed++
		return true
	}
	if b.balance >= 1000 {
		b.balance -= 1000
		b.allowed++
		return true
	}
	b.denied++
	return false
}

// Balance returns the tokens left.
func (b *Budget) Balance() float64 {
	b.mu.Lock()
	defer b.mu.Unlock()
	return float64(b.balance) / 1000
}

// Stats returns how many retries were allowed and denied.
func (b *Budget) Stats() (allowed, denied int64) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.allowed, b.denied
}

// BudgetSet keeps one Budget per destination (a shard, a backend, a
// service). With one shared budget, a dead shard's retries spend the
// tokens that the healthy shards need for their own transient failures;
// one budget per destination isolates them, like a bulkhead.
type BudgetSet struct {
	mu   sync.Mutex
	make func() *Budget
	m    map[string]*Budget
}

// NewBudgetSet creates budgets on demand with newBudget.
func NewBudgetSet(newBudget func() *Budget) *BudgetSet {
	return &BudgetSet{make: newBudget, m: map[string]*Budget{}}
}

// For returns the budget of one destination, creating it if needed.
func (s *BudgetSet) For(dest string) *Budget {
	s.mu.Lock()
	defer s.mu.Unlock()
	b, ok := s.m[dest]
	if !ok {
		b = s.make()
		s.m[dest] = b
	}
	return b
}

// Destinations lists the destinations seen so far, sorted.
func (s *BudgetSet) Destinations() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]string, 0, len(s.m))
	for k := range s.m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
