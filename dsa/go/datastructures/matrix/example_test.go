// Runnable examples for the matrix package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package matrix_test

import (
	"fmt"

	"tutorials/dsa/datastructures/matrix"
)

// Example applies every operation to a 2x3 matrix.
func Example() {
	a := [][]int{{1, 2, 3}, {4, 5, 6}}
	t, _ := matrix.Transpose(a)
	r, _ := matrix.RotateClockwise(a)
	p, _ := matrix.Multiply(a, t)
	s, _ := matrix.SpiralOrder(a)
	fmt.Println(t, r, p, s)

	_, err := matrix.Multiply(a, a)
	fmt.Println(err)

	row, col, _ := matrix.SearchSorted([][]int{{1, 4, 7}, {2, 5, 8}, {3, 6, 9}}, 6)
	fmt.Println(row, col)
	// Output:
	// [[1 4] [2 5] [3 6]] [[4 1] [5 2] [6 3]] [[14 32] [32 77]] [1 2 3 6 5 4]
	// inner dimensions differ: 2x3 times 2x3
	// 2 1
}
