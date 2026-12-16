package insertionsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/insertionsort"
)

// Example sorts a nearly sorted slice, insertion sort's best case.
func Example() {
	readings := []int{1, 2, 4, 3, 5}
	fmt.Println(insertionsort.InsertionSort(readings))
	fmt.Println(readings) // unchanged
	// Output:
	// [1 2 3 4 5]
	// [1 2 4 3 5]
}
