// Runnable examples for the maxsumsubarray package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package maxsumsubarray_test

import (
	"fmt"

	"tutorials/dsa/algorithms/slidingwindow/maxsumsubarray"
)

// Example: the best window of 3 is [5, 1, 3].
func Example() {
	best, err := maxsumsubarray.MaxSumSubarray([]int{2, 1, 5, 1, 3, 2}, 3)
	fmt.Println(best, err)
	// Output:
	// 9 <nil>
}
