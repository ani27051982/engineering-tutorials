// Command demo solves a Sudoku by trying digits cell by cell and
// backtracking on a dead end, and shows the errors for a bad shape and for
// clashing givens.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/backtracking/sudokusolver/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/sudokusolver"
)

func main() {
	fmt.Println("== Sudoku solver ==")
	puzzle := [][]int{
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
	solved, _ := sudokusolver.SudokuSolve(puzzle)
	fmt.Println("sudokuSolve(classic puzzle, 0 = empty) ->")
	for _, row := range solved {
		fmt.Printf("  %v\n", row)
	}
	// The input is copied, so the puzzle still has its blanks.
	fmt.Printf("input row 0 unchanged -> %v\n", puzzle[0])

	clash := make([][]int, 9)
	for i := range clash {
		clash[i] = make([]int, 9)
	}
	clash[0][0], clash[0][8] = 4, 4
	if _, err := sudokusolver.SudokuSolve(clash); err != nil {
		fmt.Printf("sudokuSolve(two 4s in row 0) -> error: %v\n", err)
	}
	if _, err := sudokusolver.SudokuSolve([][]int{{1, 2, 3}}); err != nil {
		fmt.Printf("sudokuSolve(1x3 grid) -> error: %v\n", err)
	}
}
