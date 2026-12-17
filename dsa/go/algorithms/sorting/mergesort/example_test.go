// Runnable examples for the mergesort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package mergesort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/mergesort"
)

// Example shows that MergeSort returns a new slice and is generic.
func Example() {
	scores := []int{42, 7, 19, 7, -3}
	fmt.Println(mergesort.MergeSort(scores))
	fmt.Println(scores) // unchanged
	fmt.Println(mergesort.MergeSort([]string{"pear", "fig"}))
	// Output:
	// [-3 7 7 19 42]
	// [42 7 19 7 -3]
	// [fig pear]
}
