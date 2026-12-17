// Command demo finds the fewest coins that make an amount, shows a
// coin set where greedy fails, an unreachable amount (-1) and the zero
// amount.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/dynamicprogramming/coinchange/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/coinchange"
)

func main() {
	fmt.Println("== Coin change ==")
	fmt.Printf("coinChange([1 2 5], 11) -> %d (5 + 5 + 1)\n", coinchange.CoinChange([]int{1, 2, 5}, 11))
	// Greedy takes 4 first and needs 4 + 1 + 1; the DP finds 3 + 3.
	fmt.Printf("coinChange([1 3 4], 6) -> %d (greedy would use 3 coins)\n", coinchange.CoinChange([]int{1, 3, 4}, 6))
	fmt.Printf("coinChange([2], 3) -> %d (cannot be made)\n", coinchange.CoinChange([]int{2}, 3))
	fmt.Printf("coinChange([1], 0) -> %d (zero coins for zero)\n", coinchange.CoinChange([]int{1}, 0))
	fmt.Printf("coinChange([5], -1) -> %d (a negative amount is -1, not an error)\n", coinchange.CoinChange([]int{5}, -1))
}
