// Runnable examples for the heapsort package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package heapsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/heapsort"
)

// Example sorts with a max-heap and leaves the input alone.
func Example() {
	scores := []int{42, 7, 19, 7, -3}
	fmt.Println(heapsort.HeapSort(scores))
	fmt.Println(scores) // unchanged
	// Output:
	// [-3 7 7 19 42]
	// [42 7 19 7 -3]
}
