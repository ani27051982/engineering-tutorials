// Command demo runs the Database per Service lesson and prints each step.
//
// The order service keeps its own orders and never touches the customer
// service's data: it reserves and releases credit only through the customer
// service's API, so the credit rule lives in one place. The demo places and
// cancels orders, hits the credit limit, and then shows the anti-pattern: a
// shared database where the order service applies an outdated copy of the
// rule and over-commits the customer.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/databaseperservice/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	dps "tutorials/designpatterns/microservices/databaseperservice"
)

func main() {
	fmt.Println("== Database per service ==")
	customers := dps.NewCustomerService()
	_ = customers.RegisterCustomer("ada", 10_000)
	orders := dps.NewOrderService(customers)

	credit := func() int { c, _ := customers.AvailableCredit("ada"); return c }
	o, _ := orders.PlaceOrder("o-1", "ada", 6_000)
	fmt.Printf("PlaceOrder(o-1, 6000) -> %s; ada available credit %d\n", o.Status, credit())

	// The credit check happens inside the customer service, behind its API.
	if _, err := orders.PlaceOrder("o-2", "ada", 5_000); err != nil {
		fmt.Printf("PlaceOrder(o-2, 5000) -> error: %v\n", err)
	}
	_ = orders.CancelOrder("o-1")
	st, _ := orders.OrderStatus("o-1")
	fmt.Printf("CancelOrder(o-1) -> %s; ada available credit %d\n", st, credit())
	o, _ = orders.PlaceOrder("o-2", "ada", 5_000)
	fmt.Printf("PlaceOrder(o-2, 5000) again -> %s; credit %d\n", o.Status, credit())

	// Edge case: exactly the remaining credit is allowed.
	o, _ = orders.PlaceOrder("o-3", "ada", 5_000)
	fmt.Printf("PlaceOrder(o-3, 5000 = all that is left) -> %s; credit %d\n", o.Status, credit())

	if err := orders.CancelOrder("o-1"); err != nil {
		fmt.Printf("CancelOrder(o-1 again) -> error: %v\n", err)
	}
	if _, err := orders.PlaceOrder("o-4", "zed", 100); err != nil {
		fmt.Printf("PlaceOrder(customer zed) -> error: %v\n", err)
	}

	// The anti-pattern: both services write the same table, and the order
	// service checks a stale copy of the rule (amount <= limit, ignoring
	// what is already reserved).
	db := dps.NewSharedDatabase()
	db.Customers["ada"] = &dps.SharedCustomerRow{CreditLimitCents: 10_000}
	shared := dps.NewSharedDatabaseOrderService(db)
	_ = shared.PlaceOrder("s-1", "ada", 6_000)
	_ = shared.PlaceOrder("s-2", "ada", 6_000)
	fmt.Printf("shared DB: two orders of 6000 against a 10000 limit -> reserved %d, over-committed %v\n",
		db.Customers["ada"].ReservedCents, db.OverCommitted("ada"))
}
