// Command demo runs the Timeout lesson and prints each step.
//
// A TimeLimiter gives one downstream call a fixed time; a Deadline gives a
// whole request a budget and passes only what is left to each call (deadline
// propagation), so a slow first hop leaves less time for the next. The
// downstreams are simulated on a ManualClock: they "take" time by advancing
// it, so nothing sleeps and the output is the same on every run.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/timeout/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"time"

	"tutorials/designpatterns/microservices/timeout"
)

func main() {
	fmt.Println("== Timeout ==")
	clock := timeout.NewManualClock(0)
	limiter := timeout.NewTimeLimiter(clock.Now)

	fast := &timeout.SimulatedDownstream{Clock: clock, Duration: 80 * time.Millisecond}
	slow := &timeout.SimulatedDownstream{Clock: clock, Duration: 900 * time.Millisecond}

	err := limiter.Call(200*time.Millisecond, fast.Call)
	fmt.Printf("TimeLimiter 200ms -> 80ms call: err %v (clock %dms)\n", err, clock.Now().UnixMilli())
	err = limiter.Call(200*time.Millisecond, slow.Call)
	// The caller gives up at 200ms instead of waiting the full 900ms.
	fmt.Printf("TimeLimiter 200ms -> 900ms call: error: %v (clock %dms)\n", err, clock.Now().UnixMilli())

	// A request with a 500ms budget calling three services in turn.
	dl, _ := timeout.NewDeadline(clock.Now, 500*time.Millisecond)
	inventory := &timeout.SimulatedDownstream{Clock: clock, Duration: 150 * time.Millisecond}
	pricing := &timeout.SimulatedDownstream{Clock: clock, Duration: 300 * time.Millisecond}
	shipping := &timeout.SimulatedDownstream{Clock: clock, Duration: 100 * time.Millisecond}
	for _, hop := range []struct {
		name string
		ds   *timeout.SimulatedDownstream
	}{{"inventory", inventory}, {"pricing", pricing}, {"shipping", shipping}} {
		before := dl.Remaining()
		err := dl.Call(hop.ds.Call)
		fmt.Printf("Deadline: %s (needs %v) with %v left -> err %v; %v left\n",
			hop.name, hop.ds.Duration, before, err, dl.Remaining())
	}

	// Once the budget is spent, later hops are not even called.
	extra := &timeout.SimulatedDownstream{Clock: clock, Duration: time.Millisecond}
	err = dl.Call(extra.Call)
	fmt.Printf("expired deadline -> error: %v (downstream calls %d)\n", err, extra.Calls)

	// Edge case: a per-call timeout tighter than the remaining budget wins.
	dl2, _ := timeout.NewDeadline(clock.Now, time.Second)
	err = dl2.CallWithTimeout(slow.Call, 100*time.Millisecond)
	fmt.Printf("CallWithTimeout(100ms) inside a 1s budget -> error: %v; %v left\n", err, dl2.Remaining())

	if err := limiter.Call(0, fast.Call); err != nil {
		fmt.Printf("TimeLimiter.Call(0) -> error: %v\n", err)
	}
}
