// Runnable examples for the countingsort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package countingsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/countingsort"
)

// Example sorts small integers, including negatives, without comparisons.
func Example() {
	scores := []int{42, 7, 19, 7, -3}
	fmt.Println(countingsort.CountingSort(scores))
	fmt.Println(scores) // unchanged
	// Output:
	// [-3 7 7 19 42]
	// [42 7 19 7 -3]
}
