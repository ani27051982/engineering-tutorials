// Runnable examples for the binarysearch package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package binarysearch_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/binarysearch"
)

// Example contrasts BinarySearch (where is it?) with LowerBound (where would
// it go?).
func Example() {
	sorted := []int{10, 20, 20, 20, 30}
	fmt.Println(binarysearch.BinarySearch(sorted, 20)) // leftmost of the three
	fmt.Println(binarysearch.BinarySearch(sorted, 25)) // absent
	fmt.Println(binarysearch.LowerBound(sorted, 25))   // insertion point
	fmt.Println(binarysearch.SearchRotated([]int{4, 5, 6, 7, 0, 1, 2}, 0))
	// Output:
	// 1
	// -1
	// 4
	// 4
}
