// Runnable examples for the permutations package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package permutations_test

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/permutations"
)

// Example lists the orderings of three items.
func Example() {
	fmt.Println(permutations.Permutations([]int{1, 2, 3}))
	// Output:
	// [[1 2 3] [1 3 2] [2 1 3] [2 3 1] [3 1 2] [3 2 1]]
}
