// Runnable examples for the selectionsort package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package selectionsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/selectionsort"
)

// Example sorts a hand of cards by rank.
func Example() {
	ranks := []int{11, 3, 7, 3, 1}
	fmt.Println(selectionsort.SelectionSort(ranks))
	// Output:
	// [1 3 3 7 11]
}
