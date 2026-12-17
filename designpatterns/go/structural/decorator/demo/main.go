// Command demo runs the Decorator lesson and prints each step.
//
// Each add-on wraps the beverage before it and adds its own price and name,
// so cost and description are built up layer by layer. The demo wraps by
// hand, then uses Order with names, shows that the same add-on can wrap
// twice, and shows the unknown-item error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./structural/decorator/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/structural/decorator"
)

func show(label string, b decorator.Beverage) {
	fmt.Printf("%s -> %q costs %d cents\n", label, b.Description(), b.Cost())
}

func main() {
	fmt.Println("== Decorator ==")
	var b decorator.Beverage = decorator.Espresso{}
	show("Espresso", b)
	// Each wrap returns a new Beverage around the old one; nothing is mutated.
	b = decorator.WithMilk(b)
	show("WithMilk(Espresso)", b)
	b = decorator.WithWhip(b)
	show("WithWhip(WithMilk(Espresso))", b)

	o, _ := decorator.Order("house_blend", "sugar", "sugar", "milk")
	show("Order(house_blend, sugar, sugar, milk)", o)

	// Edge case: no add-ons is just the base drink.
	plain, _ := decorator.Order("house_blend")
	show("Order(house_blend)", plain)

	if _, err := decorator.Order("latte"); err != nil {
		fmt.Printf("Order(latte) -> error: %v\n", err)
	}
	if _, err := decorator.Order("espresso", "caramel"); err != nil {
		fmt.Printf("Order(espresso, caramel) -> error: %v\n", err)
	}
}
