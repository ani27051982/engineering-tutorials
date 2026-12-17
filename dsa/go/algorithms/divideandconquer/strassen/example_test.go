// Runnable examples for the strassen package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package strassen_test

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/strassen"
)

// Example multiplies two 2x2 matrices.
func Example() {
	c, err := strassen.Strassen([][]int{{1, 2}, {3, 4}}, [][]int{{5, 6}, {7, 8}})
	fmt.Println(c, err)
	// Output:
	// [[19 22] [43 50]] <nil>
}
