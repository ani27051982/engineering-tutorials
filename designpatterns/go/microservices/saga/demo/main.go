// Command demo runs the Saga lesson and prints each step.
//
// A booking saga reserves stock, charges the card and books a courier. If a
// step fails, the steps that already succeeded are compensated in reverse
// order. The demo runs a saga that completes, one whose payment fails, one
// whose compensation also fails (COMPENSATION_FAILED, which needs a human),
// and the nil-action programming error, which panics by design.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/saga/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"
	"strings"

	"tutorials/designpatterns/microservices/saga"
)

// booking builds the same three-step saga with switchable failures.
func booking(failCharge, failRelease bool) *saga.Saga {
	ok := func() error { return nil }
	charge := ok
	if failCharge {
		charge = func() error { return errors.New("card declined") }
	}
	release := ok
	if failRelease {
		release = func() error { return errors.New("inventory service down") }
	}
	return saga.New().
		Add("reserve-stock", ok, release).
		Add("charge-card", charge, ok).
		Add("book-courier", ok, ok)
}

func show(label string, r saga.Result) {
	fmt.Printf("%s -> %s, log %v\n", label, r.Status, r.Log)
	if r.Err != nil {
		fmt.Printf("  error: %s\n", strings.ReplaceAll(r.Err.Error(), "\n", "; "))
	}
}

func main() {
	fmt.Println("== Saga ==")
	show("all steps succeed", booking(false, false).Run())
	// Only reserve-stock ran, so only it is undone; charge-card never succeeded.
	show("charge-card fails", booking(true, false).Run())
	show("charge fails and release fails", booking(true, true).Run())

	// Edge case: a step with no compensation (nil) is simply skipped on undo.
	r := saga.New().
		Add("send-email", func() error { return nil }, nil).
		Add("charge", func() error { return errors.New("timeout") }, nil).
		Run()
	show("no compensations", r)

	// Error path: a step without an action is a programming error and panics.
	func() {
		defer func() {
			if p := recover(); p != nil {
				fmt.Printf("Add(\"broken\", nil action) -> panic: %v\n", p)
			}
		}()
		saga.New().Add("broken", nil, nil)
	}()
}
