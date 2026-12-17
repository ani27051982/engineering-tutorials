// Runnable examples for the singlenumber package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package singlenumber_test

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/singlenumber"
)

// Example: the pairs 1^1 and 2^2 cancel, 4 is left.
func Example() {
	fmt.Println(singlenumber.SingleNumber([]int{4, 1, 2, 1, 2}))
	// Output:
	// 4 <nil>
}
