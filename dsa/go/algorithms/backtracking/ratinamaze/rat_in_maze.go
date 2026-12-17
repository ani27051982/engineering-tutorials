// Package ratinamaze lists every path through a 0/1 grid maze from the
// top-left to the bottom-right cell, by backtracking.
//
// Author: Animesh Kumar Dubey
package ratinamaze

import (
	"errors"
	"fmt"
	"sort"
	"strings"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrEmptyGrid is returned for a grid with no rows or an empty first row.
	ErrEmptyGrid = errors.New("grid must not be empty")
	// ErrRaggedGrid is returned when rows have different lengths.
	ErrRaggedGrid = errors.New("grid rows must have the same length")
	// ErrBadCell is returned for a cell other than 0 (wall) or 1 (open).
	ErrBadCell = errors.New("cells must be 0 or 1")
)

// moves are tried in this order: down, left, right, up. The letters are in
// alphabetical order too, so the paths are produced already sorted.
var moves = []struct {
	name   byte
	dr, dc int
}{{'D', 1, 0}, {'L', 0, -1}, {'R', 0, 1}, {'U', -1, 0}}

// RatInMaze returns every simple path from (0, 0) to (rows-1, cols-1)
// through open cells (1), as strings of the moves D, L, R, U, sorted
// ascending. A cell is used at most once per path: it is marked when the
// path enters it and unmarked when the path backs out, so other paths may
// still use it. Rectangular grids are fine.
//
// A blocked start or end gives no paths (an empty, non-nil slice). A 1x1
// open grid gives one empty path, [""].
//
// Complexity: O(4^(rows*cols)) time in the worst case (every simple path is
// explored), O(rows*cols) space for the marks and the recursion.
func RatInMaze(grid [][]int) ([]string, error) {
	if len(grid) == 0 || len(grid[0]) == 0 {
		return nil, ErrEmptyGrid
	}
	rows, cols := len(grid), len(grid[0])
	for r, row := range grid {
		if len(row) != cols {
			return nil, fmt.Errorf("%w: row %d has %d cells, row 0 has %d", ErrRaggedGrid, r, len(row), cols)
		}
		for c, v := range row {
			if v != 0 && v != 1 {
				return nil, fmt.Errorf("%w: (%d, %d) = %d", ErrBadCell, r, c, v)
			}
		}
	}
	out := []string{}
	if grid[0][0] == 0 || grid[rows-1][cols-1] == 0 {
		return out, nil
	}
	seen := make([][]bool, rows)
	for r := range seen {
		seen[r] = make([]bool, cols)
	}
	var path []byte
	var walk func(r, c int)
	walk = func(r, c int) {
		if r == rows-1 && c == cols-1 {
			out = append(out, string(path))
			return
		}
		seen[r][c] = true
		for _, m := range moves {
			nr, nc := r+m.dr, c+m.dc
			if nr >= 0 && nr < rows && nc >= 0 && nc < cols && grid[nr][nc] == 1 && !seen[nr][nc] {
				path = append(path, m.name)
				walk(nr, nc)
				path = path[:len(path)-1]
			}
		}
		seen[r][c] = false // unmark: other paths may pass through this cell
	}
	walk(0, 0)
	sort.Strings(out) // already sorted by the move order; sorting documents the contract
	return out, nil
}

// Render draws a path on a copy of the grid for debugging: '#' is a wall,
// '.' an open cell, '*' a cell on the path. It does not validate the path.
//
// Complexity: O(rows*cols + len(path)).
func Render(grid [][]int, path string) string {
	marks := make([][]byte, len(grid))
	for r, row := range grid {
		marks[r] = make([]byte, len(row))
		for c, v := range row {
			marks[r][c] = '#'
			if v == 1 {
				marks[r][c] = '.'
			}
		}
	}
	r, c := 0, 0
	mark := func() {
		if r >= 0 && r < len(marks) && c >= 0 && c < len(marks[r]) {
			marks[r][c] = '*'
		}
	}
	mark()
	for i := 0; i < len(path); i++ {
		for _, m := range moves {
			if m.name == path[i] {
				r, c = r+m.dr, c+m.dc
			}
		}
		mark()
	}
	lines := make([]string, len(marks))
	for i, m := range marks {
		lines[i] = string(m)
	}
	return strings.Join(lines, "\n")
}
