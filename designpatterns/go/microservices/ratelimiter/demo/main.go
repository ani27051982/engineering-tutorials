// Command demo runs the Rate Limiter lesson and prints each step.
//
// Each API key gets its own token bucket: a burst of up to `capacity`
// requests, refilled at `refillPerSecond`. A refused request is told how long
// to wait (RetryAfter, rounded up). The demo uses a manual clock, gives one
// key a bigger override, and shows the empty-key and invalid-limit errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/ratelimiter/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"time"

	"tutorials/designpatterns/microservices/ratelimiter"
)

func main() {
	fmt.Println("== Rate limiter ==")
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	lim, _ := ratelimiter.New(3, 2, func() time.Time { return now }) // burst 3, 2 tokens/s

	try := func(key string) {
		d, err := lim.TryAcquire(key)
		if err != nil {
			fmt.Printf("TryAcquire(%q) -> error: %v\n", key, err)
			return
		}
		if d.Allowed {
			fmt.Printf("TryAcquire(%s) -> allowed, %d left\n", key, d.Remaining)
		} else {
			fmt.Printf("TryAcquire(%s) -> refused, retry after %v\n", key, d.RetryAfter)
		}
	}
	for i := 0; i < 4; i++ {
		try("alice") // the 4th exceeds the burst of 3
	}
	// Buckets are per key: alice's burst does not affect bob.
	try("bob")

	now = now.Add(200 * time.Millisecond) // 0.4 token refilled: not enough yet
	try("alice")
	now = now.Add(300 * time.Millisecond) // 1.0 token in total: one request
	try("alice")

	// Edge case: a long idle period refills only up to capacity, never more.
	now = now.Add(time.Hour)
	for i := 0; i < 4; i++ {
		try("alice")
	}

	_ = lim.SetOverride("partner", 10, 5)
	c, r := lim.LimitsFor("partner")
	fmt.Printf("SetOverride(partner, 10, 5); LimitsFor(partner) -> capacity %d, %d/s\n", c, r)
	try("partner")

	try("")
	if _, err := ratelimiter.New(0, 1, func() time.Time { return now }); err != nil {
		fmt.Printf("New(capacity 0) -> error: %v\n", err)
	}
}
