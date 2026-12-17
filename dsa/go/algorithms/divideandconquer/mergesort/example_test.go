// Runnable examples for the mergesort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package mergesort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/mergesort"
)

// Example: (2,1), (4,1) and (4,3) are out of order.
func Example() {
	r := mergesort.MergeSortCountInversions([]int{2, 4, 1, 3, 5})
	fmt.Println(r.Sorted, r.Inversions)
	// Output:
	// [1 2 3 4 5] 3
}
