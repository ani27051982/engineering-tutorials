// Unit tests for the rate-limiting package: helpers.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"testing"
	"time"
)

// t0 is aligned to a whole minute so window boundaries in tests are easy
// to reason about.
var t0 = time.Date(2026, 1, 1, 12, 0, 0, 0, time.UTC)

// allowN calls Allow n times and returns how many were allowed.
func allowN(l Limiter, key string, n int) int {
	ok := 0
	for i := 0; i < n; i++ {
		if l.Allow(key).Allowed {
			ok++
		}
	}
	return ok
}

func expectAllowed(t *testing.T, d Decision, want bool) {
	t.Helper()
	if d.Allowed != want {
		t.Fatalf("Allowed = %v, want %v (%+v)", d.Allowed, want, d)
	}
}
