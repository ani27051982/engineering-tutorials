// Runnable examples for the poweroftwo package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package poweroftwo_test

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/poweroftwo"
)

// Example checks a few numbers.
func Example() {
	fmt.Println(poweroftwo.IsPowerOfTwo(64), poweroftwo.IsPowerOfTwo(0), poweroftwo.IsPowerOfTwo(12))
	// Output:
	// true false false
}
