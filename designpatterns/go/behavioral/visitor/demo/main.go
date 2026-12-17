// Command demo runs the Visitor lesson and prints each step.
//
// A cart holds books, electronics and food. Each new operation (tax,
// shipping, weight) is a visitor; the item types never change. Accept on
// each item calls back the visitor method for its own type (double
// dispatch). The demo also adds a fourth operation, written right here, and
// shows the invalid-item errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/visitor/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/visitor"
)

// countByKind is a new operation added without touching the item types:
// that is the trade the Visitor pattern makes.
type countByKind struct{ books, electronics, food int }

func (c *countByKind) VisitBook(visitor.Book)               { c.books++ }
func (c *countByKind) VisitElectronics(visitor.Electronics) { c.electronics++ }
func (c *countByKind) VisitFood(visitor.Food)               { c.food++ }

func main() {
	fmt.Println("== Visitor ==")
	var cart visitor.ShoppingCart
	for _, spec := range []struct {
		kind, name    string
		price, weight int64
	}{
		{"book", "Go in Action", 3999, 450},
		{"electronics", "Headphones", 12999, 1200},
		{"food", "Coffee beans", 1499, 1000},
	} {
		it, err := visitor.CreateItem(spec.kind, spec.name, spec.price, spec.weight)
		if err != nil {
			fmt.Printf("CreateItem -> error: %v\n", err)
			continue
		}
		cart.Add(it)
		fmt.Printf("Add %s %q (%d cents, %d g)\n", spec.kind, it.Name(), it.PriceCents(), it.WeightGrams())
	}

	tax := &visitor.TaxVisitor{}
	cart.Accept(tax)
	fmt.Printf("TaxVisitor -> per item %v, total %d cents (rates %v%%)\n", tax.PerItemCents(), tax.TotalCents(), visitor.TaxPercent)

	ship := &visitor.ShippingVisitor{}
	cart.Accept(ship)
	fmt.Printf("ShippingVisitor -> per item %v, total %d cents\n", ship.PerItemCents(), ship.TotalCents())

	weight := &visitor.WeightVisitor{}
	cart.Accept(weight)
	fmt.Printf("WeightVisitor -> %d g\n", weight.TotalGrams())

	count := &countByKind{}
	cart.Accept(count)
	fmt.Printf("countByKind (new visitor) -> %+v\n", *count)

	// Edge case: books over 500 g move to the dearer shipping band (the cart's
	// 450 g book paid 199).
	heavy, _ := visitor.NewBook("Encyclopedia", 9999, 2500)
	one := &visitor.ShippingVisitor{}
	heavy.Accept(one)
	fmt.Printf("ShippingVisitor on a 2500 g book -> %v\n", one.PerItemCents())

	if _, err := visitor.CreateItem("toy", "Yo-yo", 500, 50); err != nil {
		fmt.Printf("CreateItem(toy) -> error: %v\n", err)
	}
	if _, err := visitor.NewFood("Milk", -1, 1000); err != nil {
		fmt.Printf("NewFood(price -1) -> error: %v\n", err)
	}
}
