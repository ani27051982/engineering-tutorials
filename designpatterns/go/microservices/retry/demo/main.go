// Command demo runs the Retry lesson and prints each step.
//
// A Policy retries a failing call with capped exponential backoff. The demo
// injects a sleeper that records the delays instead of waiting, so you see
// the schedule (100ms, 200ms, 400ms, capped at 500ms) instantly. It also
// shows a jitter hook, a non-retryable error that stops at once, exhausting
// every attempt (no sleep after the last one) and an invalid policy.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/retry/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"
	"time"

	"tutorials/designpatterns/microservices/retry"
)

var errBadRequest = errors.New("400 bad request")

func main() {
	fmt.Println("== Retry ==")
	var slept []time.Duration
	p := retry.Policy{
		MaxAttempts: 5,
		BaseDelay:   100 * time.Millisecond,
		Multiplier:  2,
		MaxDelay:    500 * time.Millisecond,
		Sleep:       func(d time.Duration) { slept = append(slept, d) },
		// A client error will not fix itself, so retrying it only adds load.
		Retryable: func(err error) bool { return !errors.Is(err, errBadRequest) },
	}
	fmt.Printf("Delay(0..4) -> %v %v %v %v %v\n", p.Delay(0), p.Delay(1), p.Delay(2), p.Delay(3), p.Delay(4))

	// Succeeds on the third attempt.
	attempts, err := p.Do(func(attempt int) error {
		if attempt < 3 {
			return fmt.Errorf("timeout on attempt %d", attempt)
		}
		return nil
	})
	fmt.Printf("flaky call -> attempts %d, err %v, slept %v\n", attempts, err, slept)

	// Never succeeds: 5 attempts, but only 4 sleeps (none after the last).
	slept = nil
	attempts, err = p.Do(func(int) error { return errors.New("connection reset") })
	fmt.Printf("always failing -> attempts %d, slept %v\nerror: %v\n", attempts, slept, err)
	fmt.Printf("errors.Is(err, ErrExhausted) -> %v\n", errors.Is(err, retry.ErrExhausted))

	// Error path: a non-retryable error returns after one attempt.
	slept = nil
	attempts, err = p.Do(func(int) error { return errBadRequest })
	fmt.Printf("non-retryable -> attempts %d, err %v, slept %v\n", attempts, err, slept)

	// Jitter spreads clients out; here a fixed "random" halving keeps it deterministic.
	slept = nil
	j := p
	j.Jitter = func(d time.Duration) time.Duration { return d / 2 }
	_, _ = j.Do(func(attempt int) error {
		if attempt < 4 {
			return errors.New("busy")
		}
		return nil
	})
	fmt.Printf("with jitter d/2 -> slept %v\n", slept)

	if _, err := (retry.Policy{MaxAttempts: 0, Multiplier: 2}).Do(func(int) error { return nil }); err != nil {
		fmt.Printf("MaxAttempts 0 -> error: %v\n", err)
	}
}
