// Command demo runs the Event Sourcing lesson and prints each step.
//
// A bank account is never stored as a row: only its events are, and the
// current state is rebuilt by replaying them. Every append says which version
// it expects, so two writers working from the same old state cannot both
// win (optimistic concurrency). The demo opens an account, moves money,
// replays the stream, rebuilds the state as it was at an earlier version,
// provokes a concurrency conflict, and shows the domain rule errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/eventsourcing/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	es "tutorials/designpatterns/microservices/eventsourcing"
)

func main() {
	fmt.Println("== Event sourcing ==")
	store := es.NewEventStore()
	svc := es.NewAccountService(store)

	_, _ = svc.OpenAccount("acc-1", "ada")
	_, _ = svc.Deposit("acc-1", 10_000)
	v, _ := svc.Withdraw("acc-1", 2_500)
	bal, _ := svc.Balance("acc-1")
	fmt.Printf("open, deposit 10000, withdraw 2500 -> version %d, balance %d\n", v, bal)
	fmt.Printf("History(acc-1) -> %v\n", svc.History("acc-1"))

	// The state is a fold over the events, so any past state can be rebuilt.
	stream := store.ReadStream("acc-1")
	past := es.Replay("acc-1", stream[:2])
	fmt.Printf("Replay(first 2 events) -> balance %d at version %d\n", past.BalanceCents, past.Version)

	// Two writers load version 3; the first append wins, the second is refused.
	a := svc.Load("acc-1")
	evA, _ := a.Withdraw(5_000)
	evB, _ := a.Withdraw(5_000)
	_, errA := store.Append("acc-1", a.Version, evA)
	_, errB := store.Append("acc-1", a.Version, evB)
	bal, _ = svc.Balance("acc-1")
	fmt.Printf("two withdrawals from version %d -> first err %v; second error: %v; balance %d\n", a.Version, errA, errB, bal)
	fmt.Printf("errors.Is(second, ErrConcurrencyConflict) -> %v\n", errors.Is(errB, es.ErrConcurrencyConflict))

	if _, err := svc.Withdraw("acc-1", 9_999); err != nil {
		fmt.Printf("Withdraw(9999) -> error: %v\n", err)
	}
	if _, err := svc.CloseAccount("acc-1"); err != nil {
		fmt.Printf("CloseAccount with money left -> error: %v\n", err)
	}
	_, _ = svc.Withdraw("acc-1", 2_500)
	_, _ = svc.CloseAccount("acc-1")
	fmt.Printf("withdraw the rest, CloseAccount -> history %v\n", svc.History("acc-1"))

	// Edge case: a closed account still exists (its events stay) but refuses changes.
	if _, err := svc.Deposit("acc-1", 100); err != nil {
		fmt.Printf("Deposit on closed account -> error: %v\n", err)
	}
	if _, err := svc.Balance("acc-404"); err != nil {
		fmt.Printf("Balance(acc-404) -> error: %v\n", err)
	}
	fmt.Printf("ReadAll(0) -> %d events across all streams\n", len(store.ReadAll(0)))
}
