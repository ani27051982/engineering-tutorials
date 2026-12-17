// Command demo runs the Bulkhead lesson and prints each step.
//
// Each dependency gets its own small pool of slots plus a FIFO waiting
// queue, so a slow dependency can use up only its own slots. The demo fills
// the "payments" bulkhead (2 slots, 1 queue place), shows a rejection,
// promotes the queued call on release, shows that "search" is unaffected,
// and the duplicate-call, not-active and unknown-name errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/bulkhead/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	"tutorials/designpatterns/microservices/bulkhead"
)

func main() {
	fmt.Println("== Bulkhead ==")
	reg := bulkhead.NewRegistry()
	payments, _ := reg.Register("payments", 2, 1)
	search, _ := reg.Register("search", 4, 0)
	fmt.Printf("Names() -> %v\n", reg.Names())

	counts := func(b *bulkhead.Bulkhead) string {
		return fmt.Sprintf("active %d, queued %d, rejected %d", b.ActiveCount(), b.QueuedCount(), b.RejectedCount())
	}
	for _, id := range []string{"c1", "c2", "c3", "c4"} {
		a, _ := payments.Acquire(id)
		fmt.Printf("payments.Acquire(%s) -> %s (%s)\n", id, a, counts(payments))
	}

	// The other pool is untouched by the payments overload: that is the point.
	a, _ := search.Acquire("s1")
	fmt.Printf("search.Acquire(s1) -> %s (%s)\n", a, counts(search))

	promoted, ok, _ := payments.Release("c1")
	fmt.Printf("payments.Release(c1) -> promoted %q (%v); %s\n", promoted, ok, counts(payments))

	// Execute is the one-call form: run if a slot is free, else fail fast.
	err := payments.Execute(func() error { return nil })
	fmt.Printf("payments.Execute while saturated (%v) -> error: %v\n", payments.IsSaturated(), err)
	_, _, _ = payments.Release("c2")
	err = payments.Execute(func() error { return nil })
	fmt.Printf("after Release(c2) Execute -> err %v; %s\n", err, counts(payments))

	// Edge case: a bulkhead with no queue rejects as soon as its slots are full.
	tiny, _ := bulkhead.New("tiny", 1, 0)
	_, _ = tiny.Acquire("t1")
	a, _ = tiny.Acquire("t2")
	fmt.Printf("tiny(1 slot, no queue).Acquire(t2) -> %s\n", a)

	if _, err := payments.Acquire("c3"); err != nil {
		fmt.Printf("Acquire(c3 again) -> error: %v\n", err)
	}
	if _, _, err := payments.Release("ghost"); err != nil {
		fmt.Printf("Release(ghost) -> error: %v\n", err)
	}
	if _, err := reg.Get("inventory"); err != nil {
		fmt.Printf("Get(inventory) -> error: %v\n", err)
	}
	fmt.Printf("errors.Is(full, ErrBulkheadFull) -> %v\n", errors.Is(tiny.Execute(func() error { return nil }), bulkhead.ErrBulkheadFull))
}
