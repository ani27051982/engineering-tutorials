// Runnable examples for the removeduplicates package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package removeduplicates_test

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/removeduplicates"
)

// Example keeps one copy of each value of a sorted slice.
func Example() {
	fmt.Println(removeduplicates.RemoveDuplicates([]int{1, 1, 2, 3, 3}))
	fmt.Println(removeduplicates.RemoveDuplicates([]string{"a", "a", "b"}))
	// Output:
	// [1 2 3]
	// [a b]
}
