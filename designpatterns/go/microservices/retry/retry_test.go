// Unit tests for retry.go in the retry package.
//
// Author: Animesh Kumar Dubey

package retry_test

import (
	"errors"
	"reflect"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/retry"
)

var errTransient = errors.New("transient")

// recorder is an injected sleeper that remembers delays instead of waiting.
type recorder struct{ delays []time.Duration }

func (r *recorder) Sleep(d time.Duration) { r.delays = append(r.delays, d) }

func policy(rec *recorder) retry.Policy {
	return retry.Policy{MaxAttempts: 4, BaseDelay: 100 * time.Millisecond, Multiplier: 2,
		MaxDelay: 300 * time.Millisecond, Sleep: rec.Sleep}
}

// failTimes returns fn that fails n times, then succeeds.
func failTimes(n int) func(int) error {
	return func(attempt int) error {
		if attempt <= n {
			return errTransient
		}
		return nil
	}
}

func ms(v ...int) []time.Duration {
	out := []time.Duration{}
	for _, x := range v {
		out = append(out, time.Duration(x)*time.Millisecond)
	}
	return out
}

func TestSucceedsAfterRetries(t *testing.T) {
	rec := &recorder{}
	n, err := policy(rec).Do(failTimes(2))
	if err != nil || n != 3 {
		t.Fatalf("n = %d, err = %v", n, err)
	}
	if !reflect.DeepEqual(rec.delays, ms(100, 200)) {
		t.Fatalf("delays = %v", rec.delays)
	}
}

func TestGivesUpAndWrapsLastError(t *testing.T) {
	rec := &recorder{}
	n, err := policy(rec).Do(failTimes(99))
	if n != 4 || !errors.Is(err, retry.ErrExhausted) || !errors.Is(err, errTransient) {
		t.Fatalf("n = %d, err = %v", n, err)
	}
	// Capped at 300ms and no sleep after the 4th attempt.
	if !reflect.DeepEqual(rec.delays, ms(100, 200, 300)) {
		t.Fatalf("delays = %v", rec.delays)
	}
}

func TestNonRetryableFailsFast(t *testing.T) {
	rec := &recorder{}
	permanent := errors.New("bad request")
	p := policy(rec)
	p.Retryable = func(err error) bool { return !errors.Is(err, permanent) }
	n, err := p.Do(func(int) error { return permanent })
	if n != 1 || err != permanent || len(rec.delays) != 0 {
		t.Fatalf("n = %d, err = %v, delays = %v", n, err, rec.delays)
	}
}

func TestJitterHook(t *testing.T) {
	rec := &recorder{}
	p := policy(rec)
	p.Jitter = func(d time.Duration) time.Duration { return d / 2 }
	p.Do(failTimes(3))
	if !reflect.DeepEqual(rec.delays, ms(50, 100, 150)) {
		t.Fatalf("delays = %v", rec.delays)
	}
	p.Jitter = func(time.Duration) time.Duration { return -time.Second }
	rec.delays = nil
	p.Do(failTimes(1))
	if !reflect.DeepEqual(rec.delays, ms(0)) {
		t.Fatalf("negative jitter not clamped: %v", rec.delays)
	}
}

func TestDelayFormula(t *testing.T) {
	p := retry.Policy{MaxAttempts: 6, BaseDelay: 50 * time.Millisecond, Multiplier: 3, MaxDelay: time.Second}
	var got []time.Duration
	for i := range 5 {
		got = append(got, p.Delay(i))
	}
	if !reflect.DeepEqual(got, ms(50, 150, 450, 1000, 1000)) {
		t.Fatalf("delays = %v", got)
	}
}

func TestInvalidPolicy(t *testing.T) {
	for _, p := range []retry.Policy{{}, {MaxAttempts: 1}, {MaxAttempts: 1, Multiplier: 1, BaseDelay: -1}} {
		if _, err := p.Do(failTimes(0)); !errors.Is(err, retry.ErrInvalidPolicy) {
			t.Errorf("%+v: err = %v", p, err)
		}
	}
}
