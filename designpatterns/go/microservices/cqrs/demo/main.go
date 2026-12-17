// Command demo runs the CQRS lesson and prints each step.
//
// Commands go to the write model, which checks the rules and records an
// event for every change. Queries read a separate list view shaped for "all
// products in a category". A projector copies new events into the view; until
// it runs, the view lags behind (eventual consistency). The demo shows the
// lag, the projection, a checkpoint that makes re-running safe, and rejected
// commands.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/cqrs/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/microservices/cqrs"
)

func main() {
	fmt.Println("== CQRS ==")
	write := cqrs.NewCatalogWriteModel()
	view := cqrs.NewProductListView()
	projector := cqrs.NewCatalogProjector(write, view)

	_ = write.CreateProduct("PEN", "Gel pen", "stationery", 150)
	_ = write.CreateProduct("INK", "Ink refill", "stationery", 90)
	_ = write.CreateProduct("MUG", "Mug", "kitchen", 900)
	_ = write.AdjustStock("PEN", 40)
	fmt.Printf("4 commands -> write model at position %d; view lag %d\n", write.LastPosition(), projector.Lag())
	// The read side has not seen anything yet: queries are eventually consistent.
	fmt.Printf("ListCategory(stationery) before projecting -> %v\n", view.ListCategory("stationery"))

	fmt.Printf("Project() -> applied %d events, lag %d\n", projector.Project(), projector.Lag())
	fmt.Printf("Categories() -> %v\n", view.Categories())
	fmt.Printf("ListCategory(stationery) -> %+v\n", view.ListCategory("stationery"))

	_ = write.ChangePrice("PEN", 175)
	_ = write.AdjustStock("PEN", -40)
	fmt.Printf("ChangePrice + AdjustStock -> lag %d; Project() -> %d; stationery %+v\n",
		projector.Lag(), projector.Project(), view.ListCategory("stationery"))

	// Edge case: the checkpoint makes projection idempotent; nothing is applied twice.
	fmt.Printf("Project() again -> applied %d (checkpoint %d)\n", projector.Project(), view.Checkpoint())

	// Rejected commands record no event, so the view never sees them.
	for _, err := range []error{
		write.AdjustStock("MUG", -1),
		write.CreateProduct("PEN", "dup", "stationery", 1),
		write.ChangePrice("CUP", 100),
	} {
		fmt.Printf("command -> error: %v\n", err)
	}
	fmt.Printf("write model still at position %d\n", write.LastPosition())
}
