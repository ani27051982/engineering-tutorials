// Runnable examples for the fastpower package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package fastpower_test

import (
	"fmt"

	"tutorials/dsa/algorithms/math/fastpower"
)

// Example: 2^10 = 1024, and a negative base still gives a non-negative result.
func Example() {
	fmt.Println(fastpower.FastPower(2, 10, 1000))
	fmt.Println(fastpower.FastPower(-2, 3, 5))
	// Output:
	// 24 <nil>
	// 2 <nil>
}
