// Command demo uses merge sort to count inversions (pairs that are
// out of order) while sorting, on a mixed, a sorted, a reversed and a
// duplicate-heavy input.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/divideandconquer/mergesort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/mergesort"
)

func main() {
	fmt.Println("== Merge sort with inversion count ==")
	for _, xs := range [][]int{
		{2, 4, 1, 3, 5}, // (2,1) (4,1) (4,3)
		{1, 2, 3, 4},    // already sorted: 0
		{4, 3, 2, 1},    // reversed: n(n-1)/2 = 6
		{3, 3, 1},       // equal values are not an inversion
		{},
	} {
		// While merging, taking right[j] first means it was smaller than every
		// value still waiting on the left: count them all at once.
		r := mergesort.MergeSortCountInversions(xs)
		fmt.Printf("countInversions(%v) -> sorted %v, inversions %d\n", xs, r.Sorted, r.Inversions)
	}
	fmt.Println("errors -> none: every slice has an inversion count")
}
