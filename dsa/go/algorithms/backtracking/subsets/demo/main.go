// Command demo lists every subset of a few items in backtracking
// pre-order (each subset is emitted when first reached), with the empty-input
// edge case.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/backtracking/subsets/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/subsets"
)

func main() {
	fmt.Println("== Subsets ==")
	// Each item is either in or out, so n items give 2^n subsets.
	ss := subsets.Subsets([]int{1, 2, 3})
	fmt.Printf("subsets([1 2 3]) -> %d subsets %v\n", len(ss), ss)
	fmt.Printf("subsets([5 5]) -> %v (duplicate values are not merged)\n", subsets.Subsets([]int{5, 5}))
	fmt.Printf("subsets([]) -> %v (just the empty set)\n", subsets.Subsets([]int{}))
	fmt.Println("errors -> none: every list has subsets")
}
