// Command demo finds two positions in a sorted slice whose values
// add up to a target, moving a left and a right pointer towards each other;
// shows a miss and inputs too short to have a pair.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/twopointers/pairsum/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/pairsum"
)

func main() {
	fmt.Println("== Pair sum (two pointers) ==")
	xs := []int{1, 2, 4, 7, 11, 15}
	// Too small: move left right. Too large: move right left.
	fmt.Printf("pairSum(%v, 15) -> %v (4 + 11)\n", xs, pairsum.PairSum(xs, 15))
	fmt.Printf("pairSum(%v, 3) -> %v (1 + 2)\n", xs, pairsum.PairSum(xs, 3))
	fmt.Printf("pairSum([-3 -1 0 2 5], -1) -> %v (negatives are fine)\n", pairsum.PairSum([]int{-3, -1, 0, 2, 5}, -1))
	fmt.Printf("pairSum(%v, 100) -> %v (no pair)\n", xs, pairsum.PairSum(xs, 100))
	fmt.Printf("pairSum([5], 10) -> %v (one element cannot pair with itself)\n", pairsum.PairSum([]int{5}, 10))
	fmt.Println("errors -> none: a missing pair is an empty result, not an error")
}
