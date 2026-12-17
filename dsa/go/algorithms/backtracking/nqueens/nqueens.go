// Package nqueens places n queens on an n x n chessboard so that no two
// attack each other, by backtracking row by row.
//
// Author: Animesh Kumar Dubey
package nqueens

import (
	"errors"
	"fmt"
)

// ErrNegativeN is returned (wrapped) for n < 0.
var ErrNegativeN = errors.New("n must be non-negative")

// board tracks which columns and diagonals are attacked. Queens on the same
// "\" diagonal share row-col, on the same "/" diagonal share row+col, so
// three boolean arrays answer "is (row, col) safe?" in O(1) instead of
// scanning the queens placed so far.
type board struct {
	n         int
	cols      []int  // cols[row] = column of the queen in that row
	usedCol   []bool // indexed by col
	usedDiag  []bool // "\" diagonals, indexed by row-col+n-1
	usedAnti  []bool // "/" diagonals, indexed by row+col
	onSolved  func([]int)
	solutions int
}

func newBoard(n int, onSolved func([]int)) *board {
	return &board{
		n:        n,
		cols:     make([]int, 0, n),
		usedCol:  make([]bool, n),
		usedDiag: make([]bool, max(2*n-1, 0)),
		usedAnti: make([]bool, max(2*n-1, 0)),
		onSolved: onSolved,
	}
}

// place tries every safe column of row, recursing to the next row; it
// undoes each choice on the way back (that is the backtracking).
func (b *board) place(row int) {
	if row == b.n {
		b.solutions++
		if b.onSolved != nil {
			b.onSolved(b.cols)
		}
		return
	}
	for col := 0; col < b.n; col++ { // columns ascending => lexicographic output
		d, a := row-col+b.n-1, row+col
		if b.usedCol[col] || b.usedDiag[d] || b.usedAnti[a] {
			continue
		}
		b.usedCol[col], b.usedDiag[d], b.usedAnti[a] = true, true, true
		b.cols = append(b.cols, col)
		b.place(row + 1)
		b.cols = b.cols[:len(b.cols)-1]
		b.usedCol[col], b.usedDiag[d], b.usedAnti[a] = false, false, false
	}
}

// NQueensSolutions returns every placement of n non-attacking queens. Each
// solution lists the queen's column for row 0, 1, ..., n-1 (0-based). The
// solutions come out sorted lexicographically, because every row tries
// columns 0..n-1 in order. n = 0 has exactly one solution, the empty board
// [[]]; n = 2 and n = 3 have none (an empty, non-nil slice).
//
// Complexity: O(n!) time in the worst case (far less in practice thanks to
// pruning), O(n) extra space besides the output.
func NQueensSolutions(n int) ([][]int, error) {
	if n < 0 {
		return nil, fmt.Errorf("%w: %d", ErrNegativeN, n)
	}
	out := [][]int{}
	newBoard(n, func(cols []int) {
		out = append(out, append([]int{}, cols...)) // copy: cols keeps changing
	}).place(0)
	return out, nil
}

// NQueensCount returns the number of solutions without storing them (1, 1,
// 0, 0, 2, 10, 4, 40, 92 for n = 0..8).
//
// Complexity: O(n!) time worst case, O(n) space.
func NQueensCount(n int) (int, error) {
	if n < 0 {
		return 0, fmt.Errorf("%w: %d", ErrNegativeN, n)
	}
	b := newBoard(n, nil)
	b.place(0)
	return b.solutions, nil
}
