// Command demo runs the Strategy lesson and prints each step.
//
// One Checkout quotes the same cart (12 items at 250 cents) under each
// pricing strategy, swapping the strategy at run time instead of branching
// on a type. It also builds strategies from config, shows the bulk threshold
// edge case, and the invalid-parameter and negative-input errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/strategy/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/strategy"
)

func main() {
	fmt.Println("== Strategy ==")
	const unit, qty = 250, 12
	checkout := strategy.NewCheckout(nil) // nil means the Regular strategy

	pct, _ := strategy.NewPercentage(15)
	bulk, _ := strategy.NewBulk(10, 30)
	for _, s := range []strategy.PricingStrategy{strategy.Regular{}, pct, bulk} {
		// Swapping the algorithm is one call; Checkout never changes.
		checkout.SetStrategy(s)
		total, _ := checkout.Quote(unit, qty)
		fmt.Printf("%-10s Quote(%d, %d) -> %d cents\n", checkout.Strategy().Name(), unit, qty, total)
	}

	// Edge case: one item below the bulk threshold pays full price.
	under, _ := checkout.Quote(unit, 9)
	fmt.Printf("bulk       Quote(%d, 9) -> %d cents (below threshold 10)\n", unit, under)

	// Strategies can come from configuration, e.g. a JSON file or a flag.
	s, _ := strategy.FromConfig("percentage", map[string]int{"percent": 50})
	fmt.Printf("FromConfig(percentage, 50%%).Total(%d, %d) -> %d cents\n", unit, qty, s.Total(unit, qty))

	if _, err := strategy.FromConfig("bulk", map[string]int{"threshold": 5}); err != nil {
		fmt.Printf("FromConfig(bulk, no discount) -> error: %v\n", err)
	}
	if _, err := strategy.NewPercentage(120); err != nil {
		fmt.Printf("NewPercentage(120) -> error: %v\n", err)
	}
	if _, err := strategy.FromConfig("bogo", nil); err != nil {
		fmt.Printf("FromConfig(bogo) -> error: %v\n", err)
	}
	if _, err := checkout.Quote(-1, 2); err != nil {
		fmt.Printf("Quote(-1, 2) -> error: %v\n", err)
	}
}
