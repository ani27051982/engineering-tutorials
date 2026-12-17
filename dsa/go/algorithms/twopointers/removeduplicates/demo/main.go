// Command demo removes repeated values from sorted slices with a slow
// and a fast pointer, for ints and strings, including the empty slice.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/twopointers/removeduplicates/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/removeduplicates"
)

func main() {
	fmt.Println("== Remove duplicates (two pointers) ==")
	xs := []int{0, 0, 1, 1, 1, 2, 2, 3, 3, 4}
	// slow marks the last kept value; fast scans ahead for the next new one.
	out := removeduplicates.RemoveDuplicates(xs)
	fmt.Printf("removeDuplicates(%v) -> %v (length %d)\n", xs, out, len(out))
	fmt.Printf("input after the call -> %v (a new slice is returned)\n", xs)
	fmt.Printf("removeDuplicates([a a b c c]) -> %v\n", removeduplicates.RemoveDuplicates([]string{"a", "a", "b", "c", "c"}))
	fmt.Printf("removeDuplicates([1 2 3]) -> %v (nothing to remove)\n", removeduplicates.RemoveDuplicates([]int{1, 2, 3}))
	fmt.Printf("removeDuplicates([]) -> %v (empty, not nil)\n", removeduplicates.RemoveDuplicates([]int{}))
	fmt.Println("errors -> none: any sorted slice can be de-duplicated")
}
