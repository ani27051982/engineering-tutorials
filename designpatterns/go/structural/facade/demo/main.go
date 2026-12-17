// Command demo runs the Facade lesson and prints each step.
//
// OrderFacade.PlaceOrder hides three subsystems (inventory, payment,
// shipping) behind one call. The demo places a good order, then two that fail
// part way, and prints stock, balance and shipments after each to show that
// the facade undoes the earlier steps when a later one fails.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./structural/facade/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/structural/facade"
)

func main() {
	fmt.Println("== Facade ==")
	inv := facade.NewInventory()
	inv.AddProduct("BOOK", 1500, 3)
	pay := facade.NewPayment()
	pay.Deposit("ada", 4000)
	ship := facade.NewShipping()
	shop := facade.NewOrderFacade(inv, pay, ship)

	state := func() string {
		return fmt.Sprintf("stock %d, ada balance %d, active shipments %d",
			inv.Available("BOOK"), pay.Balance("ada"), ship.ActiveShipments())
	}
	fmt.Printf("start -> %s\n", state())

	r, err := shop.PlaceOrder("ada", "BOOK", 2, "1 Main St")
	fmt.Printf("PlaceOrder(ada, BOOK x2) -> %+v err %v; %s\n", r, err, state())

	// Payment fails after stock was reserved: the facade releases the stock.
	_, err = shop.PlaceOrder("ada", "BOOK", 1, "1 Main St")
	fmt.Printf("PlaceOrder(ada, BOOK x1, balance too low) -> error: %v; %s\n", err, state())

	// Shipping fails last: the facade refunds the charge and releases stock.
	pay.Deposit("ada", 5000)
	_, err = shop.PlaceOrder("ada", "BOOK", 1, "  ")
	fmt.Printf("PlaceOrder(blank address) -> error: %v; %s\n", err, state())

	// Validation errors stop before any subsystem changes.
	_, err = shop.PlaceOrder("ada", "BOOK", 5, "1 Main St")
	fmt.Printf("PlaceOrder(BOOK x5) -> error: %v\n", err)
	_, err = shop.PlaceOrder("ada", "PEN", 1, "1 Main St")
	fmt.Printf("PlaceOrder(PEN) -> error: %v\n", err)
}
