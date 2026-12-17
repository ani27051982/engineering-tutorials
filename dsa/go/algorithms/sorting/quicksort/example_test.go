// Runnable examples for the quicksort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package quicksort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/quicksort"
)

// Example shows that QuickSort returns a new slice and leaves the input alone.
func Example() {
	scores := []int{42, 7, 19, 7, -3}
	fmt.Println(quicksort.QuickSort(scores))
	fmt.Println(scores) // unchanged
	// Output:
	// [-3 7 7 19 42]
	// [42 7 19 7 -3]
}
