// Package strassen multiplies integer matrices with Strassen's algorithm:
// seven recursive half-size products instead of eight.
//
// Author: Animesh Kumar Dubey
package strassen

import (
	"errors"
	"fmt"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrEmptyMatrix is returned for [] or [[]].
	ErrEmptyMatrix = errors.New("matrix must not be empty")
	// ErrRaggedMatrix is returned when rows have different lengths.
	ErrRaggedMatrix = errors.New("matrix rows must have the same length")
	// ErrDimensionMismatch is returned when cols(a) != rows(b).
	ErrDimensionMismatch = errors.New("cols(a) must equal rows(b)")
)

// matrix is a square block used inside the recursion.
type matrix [][]int

func newMatrix(n int) matrix {
	m := make(matrix, n)
	for i := range m {
		m[i] = make([]int, n)
	}
	return m
}

func checkMatrix(name string, m [][]int) error {
	if len(m) == 0 || len(m[0]) == 0 {
		return fmt.Errorf("%w: %s", ErrEmptyMatrix, name)
	}
	for i, row := range m {
		if len(row) != len(m[0]) {
			return fmt.Errorf("%w: %s row %d has %d entries, row 0 has %d", ErrRaggedMatrix, name, i, len(row), len(m[0]))
		}
	}
	return nil
}

// Strassen returns the product a x b (rows(a) x cols(b)).
//
// Both operands are zero-padded to s x s, s = the smallest power of two >=
// max(rows(a), cols(a), cols(b)), so every block splits evenly into four
// quadrants. With A = [A11 A12; A21 A22] and B likewise, the seven products
//
//	M1 = (A11 + A22)(B11 + B22)   M5 = (A11 + A12) B22
//	M2 = (A21 + A22) B11          M6 = (A21 - A11)(B11 + B12)
//	M3 = A11 (B12 - B22)          M7 = (A12 - A22)(B21 + B22)
//	M4 = A22 (B21 - B11)
//
// give C11 = M1 + M4 - M5 + M7, C12 = M3 + M5, C21 = M2 + M4 and
// C22 = M1 - M2 + M3 + M6. Seven half-size multiplications instead of eight
// gives T(n) = 7T(n/2) + O(n^2) = O(n^log2(7)). The recursion goes all the
// way down to 1x1 blocks to show the algorithm in its pure form; real code
// switches to the naive product below a threshold (around 64), where the
// extra additions cost more than the saved multiplication. Finally the
// padding is cut off. a and b are not modified.
//
// Complexity: O(n^2.81) time, O(n^2) space per level (O(n^2) overall).
func Strassen(a, b [][]int) ([][]int, error) {
	if err := checkMatrix("a", a); err != nil {
		return nil, err
	}
	if err := checkMatrix("b", b); err != nil {
		return nil, err
	}
	if len(a[0]) != len(b) {
		return nil, fmt.Errorf("%w: a is %dx%d, b is %dx%d", ErrDimensionMismatch, len(a), len(a[0]), len(b), len(b[0]))
	}
	size := 1
	for size < max(len(a), len(a[0]), len(b[0])) {
		size *= 2
	}
	c := multiply(pad(a, size), pad(b, size))
	out := make([][]int, len(a)) // strip the padding
	for i := range out {
		out[i] = append([]int{}, c[i][:len(b[0])]...)
	}
	return out, nil
}

// pad copies m into the top-left corner of a size x size zero matrix.
func pad(m [][]int, size int) matrix {
	p := newMatrix(size)
	for i, row := range m {
		copy(p[i], row)
	}
	return p
}

// multiply is the Strassen recursion on two n x n matrices, n a power of 2.
func multiply(x, y matrix) matrix {
	n := len(x)
	if n == 1 {
		return matrix{{x[0][0] * y[0][0]}}
	}
	h := n / 2
	a11, a12, a21, a22 := quadrant(x, 0, 0), quadrant(x, 0, h), quadrant(x, h, 0), quadrant(x, h, h)
	b11, b12, b21, b22 := quadrant(y, 0, 0), quadrant(y, 0, h), quadrant(y, h, 0), quadrant(y, h, h)

	m1 := multiply(add(a11, a22), add(b11, b22))
	m2 := multiply(add(a21, a22), b11)
	m3 := multiply(a11, sub(b12, b22))
	m4 := multiply(a22, sub(b21, b11))
	m5 := multiply(add(a11, a12), b22)
	m6 := multiply(sub(a21, a11), add(b11, b12))
	m7 := multiply(sub(a12, a22), add(b21, b22))

	c11 := add(sub(add(m1, m4), m5), m7)
	c12 := add(m3, m5)
	c21 := add(m2, m4)
	c22 := add(add(sub(m1, m2), m3), m6)

	c := newMatrix(n)
	for i := 0; i < h; i++ {
		copy(c[i][:h], c11[i])
		copy(c[i][h:], c12[i])
		copy(c[i+h][:h], c21[i])
		copy(c[i+h][h:], c22[i])
	}
	return c
}

// quadrant copies the h x h block of m starting at (r, c), h = len(m)/2.
func quadrant(m matrix, r, c int) matrix {
	h := len(m) / 2
	q := make(matrix, h)
	for i := range q {
		q[i] = append([]int{}, m[r+i][c:c+h]...)
	}
	return q
}

func add(x, y matrix) matrix {
	z := newMatrix(len(x))
	for i := range x {
		for j := range x[i] {
			z[i][j] = x[i][j] + y[i][j]
		}
	}
	return z
}

func sub(x, y matrix) matrix {
	z := newMatrix(len(x))
	for i := range x {
		for j := range x[i] {
			z[i][j] = x[i][j] - y[i][j]
		}
	}
	return z
}
