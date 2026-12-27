// Package matrixchainmultiplication finds the cheapest order in which to
// multiply a chain of matrices, with interval dynamic programming.
//
// Author: Animesh Kumar Dubey
package matrixchainmultiplication

import (
	"errors"
	"fmt"
	"math"
	"strconv"
	"strings"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrNoMatrix is returned when dims has fewer than two entries, so it
	// describes no matrix at all.
	ErrNoMatrix = errors.New("need at least two dimensions (one matrix)")
	// ErrNonPositiveDimension is returned for a dimension <= 0.
	ErrNonPositiveDimension = errors.New("dimensions must be positive")
	// ErrCostOverflow is returned when even the cheapest order needs more
	// multiplications than an int can count.
	ErrCostOverflow = errors.New("the minimum cost does not fit in an int")
)

// tooLarge marks a cost that does not fit in an int.
const tooLarge = math.MaxInt

// Result is the answer of MatrixChain. The JSON tags match the shared
// fixtures.
type Result struct {
	// Cost is the minimum number of scalar multiplications.
	Cost int `json:"cost"`
	// Parenthesization is the optimal order, e.g. "((A1A2)A3)". Every
	// product of two or more matrices has exactly one pair of parentheses.
	Parenthesization string `json:"parenthesization"`
}

// MatrixChain returns the minimum cost of multiplying A1 x A2 x ... x An,
// where Ai (1-based) has shape dims[i-1] x dims[i], and one optimal
// parenthesisation.
//
// cost[i][j] is the cheapest way to compute Ai..Aj. Splitting it as
// (Ai..Ak)(Ak+1..Aj) costs cost[i][k] + cost[k+1][j] plus one final product
// of a dims[i-1] x dims[k] matrix by a dims[k] x dims[j] one, i.e.
// dims[i-1]*dims[k]*dims[j] scalar multiplications. dims[k] is the shared
// dimension of split k, which is where most off-by-one bugs hide.
// Sub-chains are filled by increasing length so both halves are ready.
//
// Tie-break: k is scanned upwards and replaced only on a strictly smaller
// cost, so the SMALLEST optimal split is kept; this makes the string unique
// ([10, 10, 10, 10] gives "(A1(A2A3))").
//
// Large dimensions: a wrapped product could turn the most expensive split
// into the cheapest-looking one, so costs saturate at tooLarge. A split too
// expensive to count then loses to one that is not; if every order is too
// expensive the error is ErrCostOverflow.
//
// Complexity: O(n^3) time, O(n^2) space, n = len(dims) - 1.
func MatrixChain(dims []int) (Result, error) {
	if len(dims) < 2 {
		return Result{}, fmt.Errorf("%w: got %d", ErrNoMatrix, len(dims))
	}
	for i, d := range dims {
		if d <= 0 {
			return Result{}, fmt.Errorf("%w: dims[%d] = %d", ErrNonPositiveDimension, i, d)
		}
	}
	n := len(dims) - 1
	cost := make([][]int, n+1) // 1-based: cost[i][j] for 1 <= i <= j <= n
	split := make([][]int, n+1)
	for i := range cost {
		cost[i] = make([]int, n+1)
		split[i] = make([]int, n+1)
	}
	for length := 2; length <= n; length++ {
		for i := 1; i+length-1 <= n; i++ {
			j := i + length - 1
			cost[i][j] = tooLarge
			for k := i; k < j; k++ {
				c := add(add(cost[i][k], cost[k+1][j]), mul(mul(dims[i-1], dims[k]), dims[j]))
				if c < cost[i][j] { // strict: keep the first k
					cost[i][j], split[i][j] = c, k
				}
			}
		}
	}
	if cost[1][n] == tooLarge {
		return Result{}, fmt.Errorf("%w: dims = %v", ErrCostOverflow, dims)
	}
	var sb strings.Builder
	writeParen(&sb, split, 1, n)
	return Result{Cost: cost[1][n], Parenthesization: sb.String()}, nil
}

// add returns a + b for a, b >= 0, or tooLarge if the sum does not fit.
func add(a, b int) int {
	if a > tooLarge-b {
		return tooLarge
	}
	return a + b
}

// mul returns a * b for a, b > 0, or tooLarge if the product does not fit.
func mul(a, b int) int {
	if a > tooLarge/b {
		return tooLarge
	}
	return a * b
}

// writeParen appends the parenthesisation of Ai..Aj to sb, following the
// recorded best splits.
func writeParen(sb *strings.Builder, split [][]int, i, j int) {
	if i == j {
		sb.WriteString("A" + strconv.Itoa(i))
		return
	}
	sb.WriteByte('(')
	writeParen(sb, split, i, split[i][j])
	writeParen(sb, split, split[i][j]+1, j)
	sb.WriteByte(')')
}
