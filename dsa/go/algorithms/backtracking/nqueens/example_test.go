// Runnable examples for the nqueens package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package nqueens_test

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/nqueens"
)

// Example lists the two 4-queens solutions and counts the 8-queens ones.
func Example() {
	sols, _ := nqueens.NQueensSolutions(4)
	fmt.Println(sols)
	count, _ := nqueens.NQueensCount(8)
	fmt.Println(count)
	// Output:
	// [[1 3 0 2] [2 0 3 1]]
	// 92
}
