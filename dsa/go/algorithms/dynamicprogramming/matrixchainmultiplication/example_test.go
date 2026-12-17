// Runnable examples for the matrixchainmultiplication package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package matrixchainmultiplication_test

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/matrixchainmultiplication"
)

// Example is the CLRS chain of six matrices.
func Example() {
	r, err := matrixchainmultiplication.MatrixChain([]int{30, 35, 15, 5, 10, 20, 25})
	fmt.Println(r.Cost, r.Parenthesization, err)
	// Output:
	// 15125 ((A1(A2A3))((A4A5)A6)) <nil>
}
