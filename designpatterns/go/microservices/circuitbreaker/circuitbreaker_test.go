// Unit tests for circuitbreaker.go in the circuitbreaker package.
//
// Author: Animesh Kumar Dubey

package circuitbreaker_test

import (
	"errors"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/circuitbreaker"
)

type clock struct{ t time.Time }

func (c *clock) Now() time.Time { return c.t }
func (c *clock) Set(ms int64)   { c.t = time.UnixMilli(ms) }

var errBoom = errors.New("boom")

func fail() error    { return errBoom }
func succeed() error { return nil }

func newBreaker(t *testing.T, threshold int, timeout time.Duration) (*circuitbreaker.Breaker, *clock) {
	t.Helper()
	c := &clock{t: time.UnixMilli(0)}
	b, err := circuitbreaker.New(threshold, timeout, c.Now)
	if err != nil {
		t.Fatal(err)
	}
	return b, c
}

func TestOpensAtThreshold(t *testing.T) {
	b, _ := newBreaker(t, 3, time.Second)
	for i := range 3 {
		if b.State() != circuitbreaker.Closed {
			t.Fatalf("opened early after %d failures", i)
		}
		if err := b.Call(fail); !errors.Is(err, errBoom) {
			t.Fatalf("err = %v", err)
		}
	}
	if b.State() != circuitbreaker.Open {
		t.Fatalf("state = %s", b.State())
	}
}

func TestOpenRejectsWithoutCallingBackend(t *testing.T) {
	b, _ := newBreaker(t, 1, time.Second)
	b.Call(fail)
	called := false
	err := b.Call(func() error { called = true; return nil })
	if !errors.Is(err, circuitbreaker.ErrOpen) || called {
		t.Fatalf("err = %v, called = %v", err, called)
	}
}

func TestSuccessResetsFailureCount(t *testing.T) {
	b, _ := newBreaker(t, 2, time.Second)
	b.Call(fail)
	b.Call(succeed)
	b.Call(fail)
	if b.State() != circuitbreaker.Closed {
		t.Fatal("failures were not reset by the success")
	}
}

func TestHalfOpenTrial(t *testing.T) {
	b, c := newBreaker(t, 1, 100*time.Millisecond)
	b.Call(fail)
	c.Set(99)
	if err := b.Call(succeed); !errors.Is(err, circuitbreaker.ErrOpen) {
		t.Fatalf("before timeout: %v", err)
	}
	c.Set(100) // timeout is inclusive
	if err := b.Call(fail); !errors.Is(err, errBoom) || b.State() != circuitbreaker.Open {
		t.Fatalf("failed trial: %v %s", err, b.State())
	}
	c.Set(150) // only 50ms since the trial reopened the breaker
	if err := b.Call(succeed); !errors.Is(err, circuitbreaker.ErrOpen) {
		t.Fatalf("timer not restarted: %v", err)
	}
	c.Set(200)
	if err := b.Call(succeed); err != nil || b.State() != circuitbreaker.Closed {
		t.Fatalf("successful trial: %v %s", err, b.State())
	}
}

func TestOnlyOneTrialAtATime(t *testing.T) {
	b, c := newBreaker(t, 1, 10*time.Millisecond)
	b.Call(fail)
	c.Set(10)
	var inner error
	err := b.Call(func() error {
		if b.State() != circuitbreaker.HalfOpen {
			t.Errorf("state during trial = %s", b.State())
		}
		inner = b.Call(succeed) // a concurrent caller during the trial
		return nil
	})
	if err != nil || !errors.Is(inner, circuitbreaker.ErrOpen) {
		t.Fatalf("trial err = %v, concurrent err = %v", err, inner)
	}
}

func TestInvalidConfig(t *testing.T) {
	now := func() time.Time { return time.Time{} }
	for _, tc := range []struct {
		th int
		to time.Duration
	}{{0, time.Second}, {1, -1}} {
		if _, err := circuitbreaker.New(tc.th, tc.to, now); !errors.Is(err, circuitbreaker.ErrInvalidConfig) {
			t.Errorf("New(%d, %v): err = %v", tc.th, tc.to, err)
		}
	}
	if s := circuitbreaker.HalfOpen.String(); s != "HALF_OPEN" {
		t.Fatalf("String = %s", s)
	}
}
