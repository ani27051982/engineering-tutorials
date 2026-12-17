// Command demo solves 0/1 knapsack problems with a one-row DP table,
// shows why greedy by value fails, the zero-capacity edge case and the
// length-mismatch error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/dynamicprogramming/knapsack/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/knapsack"
)

func main() {
	fmt.Println("== 0/1 knapsack ==")
	w := []int{1, 3, 4, 5}
	v := []int{1, 4, 5, 7}
	// Taking the most valuable item first (weight 5, value 7) leaves room only
	// for weight 1: 8 total. The DP checks every capacity and finds 9.
	best, _ := knapsack.Knapsack(w, v, 7)
	fmt.Printf("knapsack(weights %v, values %v, capacity 7) -> %d (items of weight 3 + 4)\n", w, v, best)
	w2 := []int{10, 20, 30}
	v2 := []int{60, 100, 120}
	best, _ = knapsack.Knapsack(w2, v2, 50)
	fmt.Printf("knapsack(weights %v, values %v, capacity 50) -> %d\n", w2, v2, best)
	best, _ = knapsack.Knapsack(w, v, 0)
	fmt.Printf("knapsack(capacity 0) -> %d (nothing fits)\n", best)
	if _, err := knapsack.Knapsack([]int{1, 2}, []int{3}, 5); err != nil {
		fmt.Printf("knapsack(weights [1 2], values [3]) -> error: %v\n", err)
	}
	if _, err := knapsack.Knapsack(w, v, -1); err != nil {
		fmt.Printf("knapsack(capacity -1) -> error: %v\n", err)
	}
}
