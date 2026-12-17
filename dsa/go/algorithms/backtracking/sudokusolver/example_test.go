// Runnable examples for the sudokusolver package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package sudokusolver_test

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/sudokusolver"
)

// Example solves the Wikipedia puzzle and prints the first row.
func Example() {
	grid := [][]int{
		{5, 3, 0, 0, 7, 0, 0, 0, 0},
		{6, 0, 0, 1, 9, 5, 0, 0, 0},
		{0, 9, 8, 0, 0, 0, 0, 6, 0},
		{8, 0, 0, 0, 6, 0, 0, 0, 3},
		{4, 0, 0, 8, 0, 3, 0, 0, 1},
		{7, 0, 0, 0, 2, 0, 0, 0, 6},
		{0, 6, 0, 0, 0, 0, 2, 8, 0},
		{0, 0, 0, 4, 1, 9, 0, 0, 5},
		{0, 0, 0, 0, 8, 0, 0, 7, 9},
	}
	solved, err := sudokusolver.SudokuSolve(grid)
	fmt.Println(solved[0], err)
	// Output:
	// [5 3 4 6 7 8 9 1 2] <nil>
}
