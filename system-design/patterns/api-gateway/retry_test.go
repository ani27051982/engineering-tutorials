// Unit tests for retry.go: which requests may be retried, the backoff
// bounds and the retry budget.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"net/http"
	"testing"
	"time"
)

func TestIsIdempotent(t *testing.T) {
	for _, m := range []string{"GET", "HEAD", "OPTIONS", "PUT", "DELETE"} {
		if !IsIdempotent(m, nil) {
			t.Errorf("%s should be idempotent", m)
		}
	}
	for _, m := range []string{"POST", "PATCH"} {
		if IsIdempotent(m, http.Header{}) {
			t.Errorf("%s should not be idempotent", m)
		}
		if !IsIdempotent(m, http.Header{"Idempotency-Key": {"k"}}) {
			t.Errorf("%s with Idempotency-Key should be retryable", m)
		}
	}
}

func TestRetryableStatus(t *testing.T) {
	for code, want := range map[int]bool{502: true, 503: true, 504: true, 500: false, 429: false, 404: false} {
		if RetryableStatus(code) != want {
			t.Errorf("%d", code)
		}
	}
}

func TestBackoffFullJitterBounds(t *testing.T) {
	b := NewBackoff(10*time.Millisecond, 100*time.Millisecond, 1)
	for attempt := 1; attempt <= 8; attempt++ {
		ceil := 10 * time.Millisecond << (attempt - 1)
		if ceil > 100*time.Millisecond {
			ceil = 100 * time.Millisecond
		}
		for i := 0; i < 200; i++ {
			if d := b.Delay(attempt); d < 0 || d > ceil {
				t.Fatalf("attempt %d: %v outside [0, %v]", attempt, d, ceil)
			}
		}
	}
	// Same seed, same sequence.
	x, y := NewBackoff(10*time.Millisecond, time.Second, 9), NewBackoff(10*time.Millisecond, time.Second, 9)
	for i := 1; i < 5; i++ {
		if x.Delay(i) != y.Delay(i) {
			t.Fatal("not deterministic")
		}
	}
}

func TestRetryBudgetCapsRetries(t *testing.T) {
	b := NewRetryBudget(0.2, 10)
	granted := 0
	for i := 0; i < 1000; i++ {
		b.Deposit()
		if b.Withdraw() { // every request fails and wants a retry
			granted++
		}
	}
	// 5 starting tokens + 0.2 per request.
	if granted < 200 || granted > 206 {
		t.Fatalf("granted %d retries for 1,000 requests, want about 205", granted)
	}
	var nilBudget *RetryBudget
	if !nilBudget.Withdraw() {
		t.Fatal("no budget means unlimited")
	}
}
