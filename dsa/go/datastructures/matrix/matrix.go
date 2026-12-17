// Package matrix implements basic operations on integer matrices given as
// a slice of rows ([][]int): Add, Multiply, Transpose, RotateClockwise,
// SpiralOrder and SearchSorted (staircase search in a row- and
// column-sorted matrix).
//
// A valid matrix is either empty ([][]int{}, 0 x 0) or a non-empty list of
// non-empty rows of equal length. [[]] and ragged rows are rejected with
// ErrNotRectangular by every function. Results are new matrices (inputs are
// never modified), and a 0 x 0 result is an empty, non-nil slice.
//
// Author: Animesh Kumar Dubey
package matrix

import (
	"errors"
	"fmt"
)

// Errors returned by the package. Wrapped with details, so compare with
// errors.Is.
var (
	ErrNotRectangular = errors.New("not a rectangular matrix")
	ErrShapeMismatch  = errors.New("matrix shapes differ")
	ErrInnerDimension = errors.New("inner dimensions differ")
)

// Shape returns the number of rows and columns of a, or ErrNotRectangular
// for [[]] or ragged rows.
//
// Complexity: O(rows).
func Shape(a [][]int) (rows, cols int, err error) {
	if len(a) == 0 {
		return 0, 0, nil
	}
	cols = len(a[0])
	if cols == 0 {
		return 0, 0, fmt.Errorf("%w: rows must not be empty", ErrNotRectangular)
	}
	for i, row := range a {
		if len(row) != cols {
			return 0, 0, fmt.Errorf("%w: row %d has %d columns, row 0 has %d", ErrNotRectangular, i, len(row), cols)
		}
	}
	return len(a), cols, nil
}

// zeros returns a rows x cols matrix of zeros (an empty slice for 0 rows).
func zeros(rows, cols int) [][]int {
	out := make([][]int, rows)
	for i := range out {
		out[i] = make([]int, cols)
	}
	return out
}

// Add returns the element-wise sum a + b, or ErrShapeMismatch when the
// shapes differ.
//
// Complexity: O(m*n).
func Add(a, b [][]int) ([][]int, error) {
	m, n, err := Shape(a)
	if err != nil {
		return nil, err
	}
	m2, n2, err := Shape(b)
	if err != nil {
		return nil, err
	}
	if m != m2 || n != n2 {
		return nil, fmt.Errorf("%w: %dx%d + %dx%d", ErrShapeMismatch, m, n, m2, n2)
	}
	out := zeros(m, n)
	for i := range out {
		for j := range out[i] {
			out[i][j] = a[i][j] + b[i][j]
		}
	}
	return out, nil
}

// Multiply returns the product of an m x k matrix a and a k x n matrix b,
// an m x n matrix with out[i][j] = sum over t of a[i][t]*b[t][j]. The inner
// dimensions must agree (cols(a) == rows(b)), otherwise ErrInnerDimension;
// [] x [] is []. (Strassen's faster algorithm is in
// algorithms/divideandconquer.)
//
// Complexity: O(m*n*k).
func Multiply(a, b [][]int) ([][]int, error) {
	m, k, err := Shape(a)
	if err != nil {
		return nil, err
	}
	k2, n, err := Shape(b)
	if err != nil {
		return nil, err
	}
	if k != k2 {
		return nil, fmt.Errorf("%w: %dx%d times %dx%d", ErrInnerDimension, m, k, k2, n)
	}
	out := zeros(m, n)
	for i := 0; i < m; i++ {
		for t := 0; t < k; t++ { // i-t-j order walks both b and out row by row
			for j := 0; j < n; j++ {
				out[i][j] += a[i][t] * b[t][j]
			}
		}
	}
	return out, nil
}

// Transpose returns the n x m matrix with out[j][i] = a[i][j].
//
// Complexity: O(m*n).
func Transpose(a [][]int) ([][]int, error) {
	m, n, err := Shape(a)
	if err != nil {
		return nil, err
	}
	out := zeros(n, m)
	for i := 0; i < m; i++ {
		for j := 0; j < n; j++ {
			out[j][i] = a[i][j]
		}
	}
	return out, nil
}

// RotateClockwise returns a NEW matrix, a turned 90 degrees clockwise: an
// m x n input gives an n x m output with out[j][m-1-i] = a[i][j] (the first
// row becomes the last column). The common in-place "transpose then reverse
// each row" trick only works for square matrices; a rectangular one changes
// shape, so a new matrix is needed.
//
// Complexity: O(m*n).
func RotateClockwise(a [][]int) ([][]int, error) {
	m, n, err := Shape(a)
	if err != nil {
		return nil, err
	}
	out := zeros(n, m)
	for i := 0; i < m; i++ {
		for j := 0; j < n; j++ {
			out[j][m-1-i] = a[i][j]
		}
	}
	return out, nil
}

// SpiralOrder returns the elements in clockwise spiral order: the top row
// left to right, the right column downwards, the bottom row right to left,
// the left column upwards, then the same one layer further in. Four
// boundaries (top, bottom, left, right) shrink after each lap. When only a
// single row or column remains it is walked once: without the two guards
// below, its elements would come out twice.
//
// Complexity: O(m*n).
func SpiralOrder(a [][]int) ([]int, error) {
	m, n, err := Shape(a)
	if err != nil {
		return nil, err
	}
	out := make([]int, 0, m*n)
	top, bottom, left, right := 0, m-1, 0, n-1
	for top <= bottom && left <= right {
		for j := left; j <= right; j++ {
			out = append(out, a[top][j])
		}
		for i := top + 1; i <= bottom; i++ {
			out = append(out, a[i][right])
		}
		if top < bottom { // a single remaining row was already walked
			for j := right - 1; j >= left; j-- {
				out = append(out, a[bottom][j])
			}
		}
		if left < right { // a single remaining column was already walked
			for i := bottom - 1; i > top; i-- {
				out = append(out, a[i][left])
			}
		}
		top, bottom, left, right = top+1, bottom-1, left+1, right-1
	}
	return out, nil
}

// SearchSorted finds target in a matrix whose rows and columns are both
// ascending, with the staircase walk: start at the top-right corner; equal
// means found; a larger value rules out the rest of its column (everything
// below is larger too), so move left; a smaller value rules out the rest of
// its row, so move down. It returns the FIRST position this walk meets
// (the canonical answer with duplicates), or (-1, -1).
//
// Complexity: O(m + n): every step discards a row or a column.
func SearchSorted(a [][]int, target int) (row, col int, err error) {
	m, n, err := Shape(a)
	if err != nil {
		return -1, -1, err
	}
	for i, j := 0, n-1; i < m && j >= 0; {
		switch {
		case a[i][j] == target:
			return i, j, nil
		case a[i][j] > target:
			j--
		default:
			i++
		}
	}
	return -1, -1, nil
}
