// Runnable examples for the quickselect package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package quickselect_test

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/quickselect"
)

// Example finds the median of seven values without sorting them.
func Example() {
	median, err := quickselect.Quickselect([]int{9, 1, 8, 2, 7, 3, 6}, 4)
	fmt.Println(median, err)
	// Output:
	// 6 <nil>
}
