// Command demo runs the Circuit Breaker lesson and prints each step.
//
// After 3 consecutive failures the breaker opens and rejects calls at once
// (ErrOpen) without touching the sick dependency. After the reset timeout
// one trial call is let through (HALF_OPEN): a failed trial re-opens the
// breaker, a successful one closes it. A manual clock replaces real time, so
// the demo moves through every state deterministically.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/circuitbreaker/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"
	"time"

	"tutorials/designpatterns/microservices/circuitbreaker"
)

func main() {
	fmt.Println("== Circuit breaker ==")
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	cb, _ := circuitbreaker.New(3, 10*time.Second, func() time.Time { return now })

	healthy := false
	backendCalls := 0
	backend := func() error {
		backendCalls++
		if healthy {
			return nil
		}
		return errors.New("503 from payments")
	}
	call := func(label string) error {
		err := cb.Call(backend)
		fmt.Printf("%-22s -> err %-36v state %-9s backend calls %d\n", label, fmt.Sprint(err), cb.State(), backendCalls)
		return err
	}

	for i := 1; i <= 3; i++ {
		call(fmt.Sprintf("Call #%d (failing)", i))
	}
	// Open: the call fails fast and the backend is not called at all.
	openErr := call("Call while OPEN")
	fmt.Printf("errors.Is(that error, ErrOpen) -> %v\n", errors.Is(openErr, circuitbreaker.ErrOpen))

	now = now.Add(10 * time.Second)
	call("t+10s trial (fails)") // the failed trial re-opens and restarts the timer
	now = now.Add(5 * time.Second)
	call("t+15s (still OPEN)")

	now = now.Add(5 * time.Second)
	healthy = true
	call("t+20s trial (succeeds)")
	call("Call (CLOSED again)")

	// Edge case: a success in CLOSED resets the failure count, so failures
	// must be consecutive to trip the breaker.
	healthy = false
	call("fail")
	call("fail")
	healthy = true
	call("success resets count")
	healthy = false
	call("fail")

	if _, err := circuitbreaker.New(0, time.Second, nil); err != nil {
		fmt.Printf("New(threshold 0) -> error: %v\n", err)
	}
}
