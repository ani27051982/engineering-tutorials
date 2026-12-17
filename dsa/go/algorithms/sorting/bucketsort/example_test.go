// Runnable examples for the bucketsort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package bucketsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/bucketsort"
)

// Example sorts exam scores, which are spread fairly evenly over 0..100.
func Example() {
	scores := []int{78, 17, 39, 26, 72, 94, 21, 12, 23, 68}
	fmt.Println(bucketsort.BucketSort(scores))
	// Output:
	// [12 17 21 23 26 39 68 72 78 94]
}
