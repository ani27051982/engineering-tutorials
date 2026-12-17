// Runnable examples for the subsets package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package subsets_test

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/subsets"
)

// Example lists the subsets of three items in backtracking order.
func Example() {
	fmt.Println(subsets.Subsets([]int{1, 2, 3}))
	// Output:
	// [[] [1] [1 2] [1 2 3] [1 3] [2] [2 3] [3]]
}
