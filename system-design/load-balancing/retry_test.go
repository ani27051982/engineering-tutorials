// Unit tests for retry.go: the retry budget, backoff and idempotency.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestRetryBudgetCapsRetriesToAShareOfRequests(t *testing.T) {
	clk := newFakeClock()
	r := NewRetryBudget(0.2, 0, 1000, clk.now)
	allowed := 0
	for i := 0; i < 1000; i++ {
		r.Deposit()
		// Every request fails and wants two retries.
		for j := 0; j < 2; j++ {
			if r.TryWithdraw() {
				allowed++
			}
		}
	}
	if allowed != 200 {
		t.Fatalf("allowed %d retries for 1000 requests, want 200 (20%%)", allowed)
	}
}

func TestRetryBudgetMinimumPerSecond(t *testing.T) {
	clk := newFakeClock()
	r := NewRetryBudget(0, 3, 1, clk.now)
	got := 0
	for i := 0; i < 10; i++ {
		if r.TryWithdraw() {
			got++
		}
	}
	clk.advance(time.Second)
	if got != 3 || !r.TryWithdraw() {
		t.Fatalf("min per second: %d in the first second", got)
	}
}

func TestRetryBudgetBurstCap(t *testing.T) {
	r := NewRetryBudget(1, 0, 5, newFakeClock().now)
	for i := 0; i < 100; i++ {
		r.Deposit()
	}
	n := 0
	for r.TryWithdraw() {
		n++
	}
	if n != 5 {
		t.Fatalf("a quiet period saved up %d retries, want the burst cap 5", n)
	}
}

func TestBackoffIsJitteredAndCapped(t *testing.T) {
	rng := rand.New(rand.NewPCG(1, 1))
	seen := map[time.Duration]bool{}
	for attempt := 1; attempt <= 10; attempt++ {
		ceiling := 10 * time.Millisecond << (attempt - 1)
		if ceiling > 200*time.Millisecond {
			ceiling = 200 * time.Millisecond
		}
		for i := 0; i < 50; i++ {
			d := Backoff(attempt, 10*time.Millisecond, 200*time.Millisecond, rng)
			if d < 0 || d > ceiling {
				t.Fatalf("attempt %d: %v outside [0, %v]", attempt, d, ceiling)
			}
			seen[d] = true
		}
	}
	if len(seen) < 400 {
		t.Fatalf("only %d distinct delays: not jittered", len(seen))
	}
	if Backoff(0, time.Second, time.Second, rng) != 0 {
		t.Fatal("attempt 0 has no delay")
	}
}

func TestIdempotent(t *testing.T) {
	for m, want := range map[string]bool{"GET": true, "HEAD": true, "PUT": true, "DELETE": true, "POST": false, "PATCH": false} {
		if got := Idempotent(httptest.NewRequest(m, "/", nil)); got != want {
			t.Fatalf("%s: %v", m, got)
		}
	}
	r := httptest.NewRequest(http.MethodPost, "/pay", nil)
	r.Header.Set("Idempotency-Key", "order-42")
	if !Idempotent(r) {
		t.Fatal("POST with an Idempotency-Key may be retried")
	}
}
