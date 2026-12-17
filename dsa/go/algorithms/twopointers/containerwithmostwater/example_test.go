// Runnable examples for the containerwithmostwater package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package containerwithmostwater_test

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/containerwithmostwater"
)

// Example finds the best pair of walls: positions 1 and 8, width 7, height 7.
func Example() {
	fmt.Println(containerwithmostwater.MaxArea([]int{1, 8, 6, 2, 5, 4, 8, 3, 7}))
	// Output:
	// 49
}
