// Unit tests for budget.go.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"testing"
)

func TestBudgetAllowsTheConfiguredShare(t *testing.T) {
	b := NewBudget(0.1, 100, 0)
	for i := 0; i < 100; i++ {
		b.Deposit()
	}
	n := 0
	for b.TryWithdraw(t0) {
		n++
	}
	if n != 10 {
		t.Fatalf("100 requests at 10%% allowed %d retries", n)
	}
}

func TestBudgetCapsSavedTokens(t *testing.T) {
	b := NewBudget(1, 5, 0)
	for i := 0; i < 1000; i++ {
		b.Deposit()
	}
	if b.Balance() != 5 {
		t.Fatalf("balance %v", b.Balance())
	}
}

func TestBudgetFloorPerSecond(t *testing.T) {
	b := NewBudget(0.1, 10, 2)
	if !b.TryWithdraw(t0) || !b.TryWithdraw(t0.Add(100*ms)) || b.TryWithdraw(t0.Add(200*ms)) {
		t.Fatal("two retries per second from the floor, then none")
	}
	if !b.TryWithdraw(t0.Add(1100 * ms)) {
		t.Fatal("the floor resets every second")
	}
}

func TestBudgetSetIsolatesDestinations(t *testing.T) {
	s := NewBudgetSet(func() *Budget { return NewBudget(0.5, 10, 0) })
	for i := 0; i < 4; i++ {
		s.For("healthy").Deposit()
		s.For("dead").Deposit()
	}
	for s.For("dead").TryWithdraw(t0) {
	}
	if !s.For("healthy").TryWithdraw(t0) {
		t.Fatal("the dead destination spent the healthy one's tokens")
	}
	if got := s.Destinations(); len(got) != 2 || got[0] != "dead" {
		t.Fatal(got)
	}
}

func TestBudgetBoundsLoadDuringAnOutage(t *testing.T) {
	b := NewBudget(0.1, 10, 0)
	p := &Policy{MaxAttempts: 3, Budget: b, Sleep: NoSleep}
	calls := 0
	for i := 0; i < 1000; i++ {
		p.Do(context.Background(), true, func(context.Context, int) Attempt { calls++; return Attempt{Status: 503} })
	}
	// Without the budget: 3,000 calls. With it: at most 1,000 + 10% + nothing saved.
	if calls > 1100 {
		t.Fatalf("%d calls for 1,000 requests", calls)
	}
	allowed, denied := b.Stats()
	if allowed > 100 || denied < 900 {
		t.Fatalf("allowed %d, denied %d", allowed, denied)
	}
}
