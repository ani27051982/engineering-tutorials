// Runnable examples for the zalgorithm package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package zalgorithm_test

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/zalgorithm"
)

// Example shows a Z-array and a search.
func Example() {
	fmt.Println(zalgorithm.ZArray("aabxaab"))
	fmt.Println(zalgorithm.ZSearch("abracadabra", "abra"))
	// Output:
	// [7 1 0 0 3 1 0]
	// [0 7] <nil>
}
