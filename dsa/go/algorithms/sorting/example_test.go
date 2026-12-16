package sorting_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting"
)

// Example shows that every sort returns a new slice and leaves the input alone.
func Example() {
	scores := []int{42, 7, 19, 7, -3}
	fmt.Println(sorting.MergeSort(scores))
	fmt.Println(sorting.QuickSort(scores))
	fmt.Println(sorting.CountingSort(scores))
	fmt.Println(scores) // unchanged
	// Output:
	// [-3 7 7 19 42]
	// [-3 7 7 19 42]
	// [-3 7 7 19 42]
	// [42 7 19 7 -3]
}
