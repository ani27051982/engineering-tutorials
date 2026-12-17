// Runnable examples for the jumpsearch package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package jumpsearch_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/jumpsearch"
)

// Example looks up page numbers in a sorted index.
func Example() {
	pages := []int{2, 3, 3, 8, 13, 21, 34, 55, 89}
	fmt.Println(jumpsearch.JumpSearch(pages, 3))  // leftmost copy
	fmt.Println(jumpsearch.JumpSearch(pages, 50)) // absent
	// Output:
	// 1
	// -1
}
