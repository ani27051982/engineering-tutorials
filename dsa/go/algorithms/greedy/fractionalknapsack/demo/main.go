// Command demo fills a knapsack by value per unit of weight, taking
// part of the last item, shows a capacity that fits everything, and the
// input errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/greedy/fractionalknapsack/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/fractionalknapsack"
)

func main() {
	fmt.Println("== Fractional knapsack ==")
	w := []int{10, 20, 30}
	v := []int{60, 100, 120}
	// Ratios 6, 5, 4: take items 0 and 1 whole, then 20/30 of item 2.
	best, _ := fractionalknapsack.FractionalKnapsack(w, v, 50)
	fmt.Printf("fractionalKnapsack(weights %v, values %v, capacity 50) -> %.2f\n", w, v, best)
	fmt.Println("  (the 0/1 knapsack on the same items gives 220: splitting items pays off)")
	best, _ = fractionalknapsack.FractionalKnapsack(w, v, 100)
	fmt.Printf("fractionalKnapsack(capacity 100) -> %.2f (everything fits)\n", best)
	best, _ = fractionalknapsack.FractionalKnapsack(w, v, 0)
	fmt.Printf("fractionalKnapsack(capacity 0) -> %.2f\n", best)
	if _, err := fractionalknapsack.FractionalKnapsack([]int{0}, []int{5}, 10); err != nil {
		fmt.Printf("fractionalKnapsack(weights [0]) -> error: %v\n", err)
	}
	if _, err := fractionalknapsack.FractionalKnapsack(w, v, -5); err != nil {
		fmt.Printf("fractionalKnapsack(capacity -5) -> error: %v\n", err)
	}
}
