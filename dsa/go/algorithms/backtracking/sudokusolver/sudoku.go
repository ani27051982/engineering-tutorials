// Package sudokusolver solves 9x9 sudoku puzzles by backtracking.
//
// Author: Animesh Kumar Dubey
package sudokusolver

import (
	"errors"
	"fmt"
)

// Sentinel errors, returned wrapped with details; test with errors.Is. They
// are checked in this order.
var (
	// ErrShape is returned unless the grid has exactly 9 rows of 9 cells.
	ErrShape = errors.New("grid must be 9 rows of 9 cells")
	// ErrValueOutOfRange is returned for a cell outside 0..9.
	ErrValueOutOfRange = errors.New("cells must be 0 (empty) or 1..9")
	// ErrClashingGivens is returned when two givens already share a row,
	// column or 3x3 box.
	ErrClashingGivens = errors.New("givens clash")
	// ErrNoSolution is returned when the search exhausts every candidate.
	ErrNoSolution = errors.New("puzzle has no solution")
)

// canPlace reports whether digit v can go at (r, c): not yet in row r,
// column c or the 3x3 box holding (r, c). The box origin uses integer
// division, 3*(r/3), which rounds down to 0, 3 or 6.
func canPlace(g *[9][9]int, r, c, v int) bool {
	for k := 0; k < 9; k++ {
		if g[r][k] == v || g[k][c] == v {
			return false
		}
	}
	br, bc := 3*(r/3), 3*(c/3)
	for i := br; i < br+3; i++ {
		for j := bc; j < bc+3; j++ {
			if g[i][j] == v {
				return false
			}
		}
	}
	return true
}

// SudokuSolve returns the solved grid (0 = empty in the input). The result
// is a new grid; grid is not modified.
//
// Search: visit the empty cells in row-major order; in each, try the digits
// 1..9 ascending that do not clash; recurse to the next empty cell; if none
// works, reset the cell to 0 and return to the previous one (backtrack).
// A puzzle with several solutions returns the first in this order.
//
// The input is validated first (shape, values, clashing givens), because the
// search assumes the givens are consistent and would otherwise fail with a
// misleading "no solution" or, worse, return a grid that breaks the rules.
//
// Complexity: exponential in the number of empty cells in the worst case
// (at most 9^empties), O(81) extra space for the grid plus the recursion.
func SudokuSolve(grid [][]int) ([][]int, error) {
	if len(grid) != 9 {
		return nil, fmt.Errorf("%w: %d rows", ErrShape, len(grid))
	}
	for r, row := range grid {
		if len(row) != 9 {
			return nil, fmt.Errorf("%w: row %d has %d cells", ErrShape, r, len(row))
		}
	}
	var g [9][9]int // a fixed-size copy: the input stays untouched
	for r := range grid {
		for c, v := range grid[r] {
			if v < 0 || v > 9 {
				return nil, fmt.Errorf("%w: (%d, %d) = %d", ErrValueOutOfRange, r, c, v)
			}
			g[r][c] = v
		}
	}
	for r := 0; r < 9; r++ {
		for c := 0; c < 9; c++ {
			if v := g[r][c]; v != 0 {
				g[r][c] = 0 // a given must not clash with itself
				ok := canPlace(&g, r, c, v)
				g[r][c] = v
				if !ok {
					return nil, fmt.Errorf("%w: %d at (%d, %d)", ErrClashingGivens, v, r, c)
				}
			}
		}
	}
	var empties [][2]int
	for r := 0; r < 9; r++ {
		for c := 0; c < 9; c++ {
			if g[r][c] == 0 {
				empties = append(empties, [2]int{r, c})
			}
		}
	}
	var fill func(k int) bool
	fill = func(k int) bool {
		if k == len(empties) {
			return true
		}
		r, c := empties[k][0], empties[k][1]
		for v := 1; v <= 9; v++ {
			if canPlace(&g, r, c, v) {
				g[r][c] = v
				if fill(k + 1) {
					return true
				}
			}
		}
		g[r][c] = 0 // restore before backtracking, or later checks see a stale digit
		return false
	}
	if !fill(0) {
		return nil, ErrNoSolution
	}
	out := make([][]int, 9)
	for r := range out {
		out[r] = append([]int{}, g[r][:]...)
	}
	return out, nil
}
