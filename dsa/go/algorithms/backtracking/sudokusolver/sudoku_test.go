// Unit tests for sudoku.go in the sudokusolver package.
//
// Author: Animesh Kumar Dubey

package sudokusolver

import (
	"errors"
	"reflect"
	"testing"
)

func puzzle() [][]int {
	return [][]int{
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
}

func solution() [][]int {
	return [][]int{
		{5, 3, 4, 6, 7, 8, 9, 1, 2},
		{6, 7, 2, 1, 9, 5, 3, 4, 8},
		{1, 9, 8, 3, 4, 2, 5, 6, 7},
		{8, 5, 9, 7, 6, 1, 4, 2, 3},
		{4, 2, 6, 8, 5, 3, 7, 9, 1},
		{7, 1, 3, 9, 2, 4, 8, 5, 6},
		{9, 6, 1, 5, 3, 7, 2, 8, 4},
		{2, 8, 7, 4, 1, 9, 6, 3, 5},
		{3, 4, 5, 2, 8, 6, 1, 7, 9},
	}
}

func TestSudokuSolve(t *testing.T) {
	in := puzzle()
	got, err := SudokuSolve(in)
	if err != nil || !reflect.DeepEqual(got, solution()) {
		t.Fatalf("got %v, %v", got, err)
	}
	if !reflect.DeepEqual(in, puzzle()) {
		t.Error("input was modified")
	}
	// A solved grid is its own solution.
	if got, err := SudokuSolve(solution()); err != nil || !reflect.DeepEqual(got, solution()) {
		t.Errorf("solved grid: %v, %v", got, err)
	}
}

// An empty grid has many solutions; the contract's search order picks the
// one whose first row is 1..9.
func TestSudokuSolveEmptyGridFollowsSearchOrder(t *testing.T) {
	empty := make([][]int, 9)
	for i := range empty {
		empty[i] = make([]int, 9)
	}
	got, err := SudokuSolve(empty)
	if err != nil || !reflect.DeepEqual(got[0], []int{1, 2, 3, 4, 5, 6, 7, 8, 9}) {
		t.Fatalf("got %v, %v", got, err)
	}
}

func TestSudokuSolveErrors(t *testing.T) {
	short := puzzle()[:8]
	ragged := puzzle()
	ragged[4] = ragged[4][:8]
	outOfRange := puzzle()
	outOfRange[0][2] = 10
	negative := puzzle()
	negative[0][2] = -1
	clash := puzzle()
	clash[0][2] = 5 // second 5 in row 0
	boxClash := puzzle()
	boxClash[1][1] = 8 // the box already has an 8 at (2, 2)
	// Cell (0, 0) has no candidate: row 0 holds 1..8 and column 0 holds 9.
	dead := [][]int{
		{0, 1, 2, 3, 4, 5, 6, 7, 8},
		{0, 0, 0, 0, 0, 0, 0, 0, 0},
		{0, 0, 0, 0, 0, 0, 0, 0, 0},
		{0, 0, 0, 0, 0, 0, 0, 0, 0},
		{9, 0, 0, 0, 0, 0, 0, 0, 0},
		{0, 0, 0, 0, 0, 0, 0, 0, 0},
		{0, 0, 0, 0, 0, 0, 0, 0, 0},
		{0, 0, 0, 0, 0, 0, 0, 0, 0},
		{0, 0, 0, 0, 0, 0, 0, 0, 0},
	}
	cases := []struct {
		name string
		grid [][]int
		want error
	}{
		{"nil", nil, ErrShape},
		{"8 rows", short, ErrShape},
		{"ragged", ragged, ErrShape},
		{"10", outOfRange, ErrValueOutOfRange},
		{"-1", negative, ErrValueOutOfRange},
		{"row clash", clash, ErrClashingGivens},
		{"box clash", boxClash, ErrClashingGivens},
		{"dead cell", dead, ErrNoSolution},
	}
	for _, c := range cases {
		if _, err := SudokuSolve(c.grid); !errors.Is(err, c.want) {
			t.Errorf("%s: error = %v, want %v", c.name, err, c.want)
		}
	}
}
