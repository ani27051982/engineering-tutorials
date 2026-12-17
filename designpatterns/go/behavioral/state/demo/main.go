// Command demo runs the State lesson and prints each step.
//
// An Order delegates every event to its current state object, so each state
// decides which events it accepts. The demo walks the happy path, shows a
// refused transition (a typed *TransitionError that also matches
// ErrInvalidTransition), an unknown event, cancelling, and Save/Restore of
// the state.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/state/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	"tutorials/designpatterns/behavioral/state"
)

func main() {
	fmt.Println("== State ==")
	o := state.NewOrder("A-1")
	fmt.Printf("NewOrder(A-1) -> %s\n", o.Status())

	for _, ev := range []string{"pay", "ship"} {
		err := o.Apply(ev)
		fmt.Printf("Apply(%s) -> %s (err %v)\n", ev, o.Status(), err)
	}

	snap := o.Save() // remember SHIPPED before the next step

	// Error path: a shipped order cannot be cancelled, and the state stays.
	err := o.Cancel()
	fmt.Printf("Cancel() -> error: %v; still %s\n", err, o.Status())
	// The error is typed and wraps a sentinel, so callers can match either way.
	var te *state.TransitionError
	if errors.As(err, &te) {
		fmt.Printf("errors.As(*TransitionError) -> from %s, event %s; errors.Is(ErrInvalidTransition) -> %v\n",
			te.From, te.Event, errors.Is(err, state.ErrInvalidTransition))
	}

	_ = o.Deliver()
	fmt.Printf("Deliver() -> %s\n", o.Status())
	if err := o.Pay(); err != nil {
		fmt.Printf("Pay() on a delivered order -> error: %v\n", err)
	}
	_ = o.Restore(snap)
	fmt.Printf("Restore(saved) -> %s\n", o.Status())

	// Edge case: an order can be cancelled straight from NEW, and then
	// accepts nothing at all.
	b := state.NewOrder("B-2")
	_ = b.Cancel()
	fmt.Printf("NewOrder(B-2).Cancel() -> %s; Pay() -> error: %v\n", b.Status(), b.Pay())

	if err := o.Apply("refund"); err != nil {
		fmt.Printf("Apply(refund) -> error: %v\n", err)
	}
	if err := o.Restore(state.Memento{}); err != nil {
		fmt.Printf("Restore(zero Memento) -> error: %v\n", err)
	}
}
