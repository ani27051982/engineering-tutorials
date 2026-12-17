// Runnable examples for the naive package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package naive_test

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/naive"
)

// Example finds overlapping matches.
func Example() {
	fmt.Println(naive.NaiveSearch("abababa", "aba"))
	// Output:
	// [0 2 4] <nil>
}
