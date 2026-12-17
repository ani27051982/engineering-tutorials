// Command demo shows LowerBound, BinarySearch (leftmost match among
// duplicates) and SearchRotated on a rotated sorted slice, with misses.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/searching/binarysearch/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/binarysearch"
)

func main() {
	fmt.Println("== Binary search ==")
	xs := []int{1, 3, 3, 3, 5, 8, 13}
	// Halve the range each step: O(log n), but only on sorted input.
	fmt.Printf("binarySearch(%v, 8) -> %d\n", xs, binarysearch.BinarySearch(xs, 8))
	fmt.Printf("binarySearch(%v, 3) -> %d (leftmost of three)\n", xs, binarysearch.BinarySearch(xs, 3))
	fmt.Printf("lowerBound(%v, 4) -> %d (insertion point that keeps it sorted)\n", xs, binarysearch.LowerBound(xs, 4))
	fmt.Printf("lowerBound(%v, 99) -> %d (past the end)\n", xs, binarysearch.LowerBound(xs, 99))
	rot := []int{4, 5, 6, 7, 0, 1, 2}
	// One half of a rotated slice is always sorted; keep the half that can hold target.
	fmt.Printf("searchRotated(%v, 1) -> %d\n", rot, binarysearch.SearchRotated(rot, 1))
	fmt.Printf("searchRotated(%v, 3) -> %d\n", rot, binarysearch.SearchRotated(rot, 3))
	fmt.Printf("binarySearch([], 1) -> %d (empty slice)\n", binarysearch.BinarySearch([]int{}, 1))
	fmt.Printf("binarySearch(%v, 4) -> %d (absent is -1, not an error)\n", xs, binarysearch.BinarySearch(xs, 4))
}
