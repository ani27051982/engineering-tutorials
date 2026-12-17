// Unit tests for ratelimiter.go in the ratelimiter package.
//
// Author: Animesh Kumar Dubey

package ratelimiter_test

import (
	"errors"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/ratelimiter"
)

type clock struct{ t time.Time }

func (c *clock) Now() time.Time      { return c.t }
func (c *clock) SetMS(ms int64)      { c.t = time.UnixMilli(ms) }
func (c *clock) Add(d time.Duration) { c.t = c.t.Add(d) }

func newLimiter(t *testing.T, capacity, refill int64) (*ratelimiter.Limiter, *clock) {
	t.Helper()
	c := &clock{t: time.UnixMilli(0)}
	l, err := ratelimiter.New(capacity, refill, c.Now)
	if err != nil {
		t.Fatal(err)
	}
	return l, c
}

func try(t *testing.T, l *ratelimiter.Limiter, key string) ratelimiter.Decision {
	t.Helper()
	d, err := l.TryAcquire(key)
	if err != nil {
		t.Fatal(err)
	}
	return d
}

func TestBurstThenRetryAfter(t *testing.T) {
	l, c := newLimiter(t, 2, 1)
	want := []ratelimiter.Decision{{true, 0, 1}, {true, 0, 0}, {false, time.Second, 0}}
	for i, w := range want {
		if got := try(t, l, "k"); got != w {
			t.Fatalf("request %d: got %+v, want %+v", i, got, w)
		}
	}
	c.SetMS(400)
	if got := try(t, l, "k").RetryAfter; got != 600*time.Millisecond {
		t.Fatalf("retry after %v", got)
	}
}

func TestWaitingExactlyRetryAfterSucceeds(t *testing.T) {
	l, c := newLimiter(t, 1, 3)
	try(t, l, "k")
	wait := try(t, l, "k").RetryAfter
	if wait != 334*time.Millisecond {
		t.Fatalf("wait %v", wait)
	}
	c.Add(wait)
	if !try(t, l, "k").Allowed {
		t.Fatal("not allowed after waiting RetryAfter")
	}
}

func TestKeysDoNotShareABucket(t *testing.T) {
	l, _ := newLimiter(t, 1, 1)
	if !try(t, l, "a").Allowed || try(t, l, "a").Allowed || !try(t, l, "b").Allowed {
		t.Fatal("keys interfered")
	}
}

func TestRefillNeverExceedsCapacityEvenAfterYears(t *testing.T) {
	l, c := newLimiter(t, 2, 1_000_000)
	try(t, l, "k")
	c.Add(50 * 365 * 24 * time.Hour)
	if got := try(t, l, "k").Remaining; got != 1 {
		t.Fatalf("remaining %d", got)
	}
}

func TestOverridesApplyToOneKeyAndOnlyClamp(t *testing.T) {
	l, _ := newLimiter(t, 5, 1)
	if err := l.SetOverride("partner", 10, 10); err != nil {
		t.Fatal(err)
	}
	if c, r := l.LimitsFor("partner"); c != 10 || r != 10 {
		t.Fatalf("partner limits %d %d", c, r)
	}
	if c, r := l.LimitsFor("other"); c != 5 || r != 1 {
		t.Fatalf("other limits %d %d", c, r)
	}
	if got := try(t, l, "partner").Remaining; got != 9 {
		t.Fatalf("partner remaining %d", got)
	}
	try(t, l, "k")
	_ = l.SetOverride("k", 2, 1)
	if got := try(t, l, "k").Remaining; got != 1 {
		t.Fatalf("after clamp %d", got)
	}
	_ = l.SetOverride("k", 50, 1)
	if got := try(t, l, "k").Remaining; got != 0 {
		t.Fatalf("raising the capacity must not add tokens: %d", got)
	}
}

func TestErrors(t *testing.T) {
	if _, err := ratelimiter.New(0, 1, time.Now); !errors.Is(err, ratelimiter.ErrInvalidLimits) {
		t.Errorf("capacity 0: %v", err)
	}
	if _, err := ratelimiter.New(1, 0, time.Now); !errors.Is(err, ratelimiter.ErrInvalidLimits) {
		t.Errorf("refill 0: %v", err)
	}
	l, _ := newLimiter(t, 1, 1)
	if err := l.SetOverride("k", 0, 1); !errors.Is(err, ratelimiter.ErrInvalidLimits) {
		t.Errorf("override 0: %v", err)
	}
	if err := l.SetOverride("", 1, 1); !errors.Is(err, ratelimiter.ErrEmptyKey) {
		t.Errorf("override empty: %v", err)
	}
	if _, err := l.TryAcquire(""); !errors.Is(err, ratelimiter.ErrEmptyKey) {
		t.Errorf("empty key: %v", err)
	}
}
