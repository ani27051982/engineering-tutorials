// Command demo lists every ordering of a few items by choosing an
// unused item at each depth and undoing the choice afterwards, with the
// duplicate-values and empty-input edge cases.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/backtracking/permutations/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/permutations"
)

func main() {
	fmt.Println("== Permutations ==")
	ps := permutations.Permutations([]int{1, 2, 3})
	fmt.Printf("permutations([1 2 3]) -> %d lists %v\n", len(ps), ps)
	// Positions are permuted, not values, so equal values are not merged.
	fmt.Printf("permutations([1 1 2]) -> %v\n", permutations.Permutations([]int{1, 1, 2}))
	fmt.Printf("permutations([]) -> %v (one way to arrange nothing)\n", permutations.Permutations([]int{}))
	fmt.Printf("permutations of 6 items -> %d lists (n! grows fast)\n", len(permutations.Permutations([]int{1, 2, 3, 4, 5, 6})))
	fmt.Println("errors -> none: every list has permutations")
}
