// Runnable examples for the countsetbits package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package countsetbits_test

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/countsetbits"
)

// Example: 11 is 1011 in binary.
func Example() {
	fmt.Println(countsetbits.CountSetBits(11))
	// Output:
	// 3 <nil>
}
