// Command demo runs the Chain of Responsibility lesson and prints each step.
//
// An expense claim walks TeamLead -> Manager -> Director until one handler
// can approve it; Result.Path shows every handler that looked at it. The demo
// also builds a shorter custom chain, starts in the middle of the default
// chain, and shows a rejection and the negative-amount error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/chainofresponsibility/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	cor "tutorials/designpatterns/behavioral/chainofresponsibility"
)

func show(label string, start cor.Approver, cents int64) {
	r, err := cor.Approve(start, cents)
	if err != nil {
		fmt.Printf("%s Approve(%d) -> error: %v\n", label, cents, err)
		return
	}
	fmt.Printf("%s Approve(%d) -> %s (approved %v, path %v)\n", label, cents, r.ApprovedBy, r.Approved(), r.Path)
}

func main() {
	fmt.Println("== Chain of responsibility ==")
	head := cor.DefaultChain()
	// Amounts are cents: 100_000 = 1,000.00.
	for _, cents := range []int64{50_000, 100_000, 300_000, 1_500_000, 5_000_000} {
		show("default", head, cents)
	}

	// The sender only knows the head; any handler can be the start.
	show("from Manager", head.NextHandler(), 50_000)

	// A custom chain skips the manager: the chain is data, not code.
	lead := cor.NewTeamLead()
	lead.SetNext(cor.NewDirector())
	show("lead->director", lead, 300_000)

	// Edge case: zero is a valid claim and the first handler takes it.
	show("default", head, 0)
	show("default", head, -1)
}
