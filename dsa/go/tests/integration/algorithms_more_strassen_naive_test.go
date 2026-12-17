//go:build integration

// Integration tests: algorithms more strassen naive.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/divideandconquer/strassen"
	"tutorials/dsa/algorithms/dynamicprogramming/matrixchainmultiplication"
)

// moreNaiveMultiply is the schoolbook triple loop.
func moreNaiveMultiply(a, b [][]int) [][]int {
	c := make([][]int, len(a))
	for i := range a {
		c[i] = make([]int, len(b[0]))
		for j := range b[0] {
			for k := range b {
				c[i][j] += a[i][k] * b[k][j]
			}
		}
	}
	return c
}

func moreRandomMatrix(rng *rand.Rand, rows, cols int) [][]int {
	m := make([][]int, rows)
	for i := range m {
		m[i] = make([]int, cols)
		for j := range m[i] {
			m[i][j] = rng.Intn(41) - 20
		}
	}
	return m
}

func moreEqualMatrices(x, y [][]int) bool {
	return slices.EqualFunc(x, y, func(a, b []int) bool { return slices.Equal(a, b) })
}

// Strassen equals the naive product on seeded random rectangular matrices,
// including sizes that need padding (3, 5, 6, 7, ...).
func TestMoreStrassenAgreesWithNaiveMultiplication(t *testing.T) {
	rng := rand.New(rand.NewSource(99))
	for trial := 0; trial < 150; trial++ {
		r, k, c := 1+rng.Intn(12), 1+rng.Intn(12), 1+rng.Intn(12)
		a, b := moreRandomMatrix(rng, r, k), moreRandomMatrix(rng, k, c)
		got, err := strassen.Strassen(a, b)
		if err != nil || !moreEqualMatrices(got, moreNaiveMultiply(a, b)) {
			t.Fatalf("%dx%d times %dx%d: Strassen disagrees with the naive product (%v)", r, k, k, c, err)
		}
	}
}

// Multiplying a chain in the order MatrixChain chooses (with Strassen for
// each product) gives the same matrix as multiplying left to right, because
// the product is associative; only the cost differs.
func TestMoreMatrixChainOrderGivesTheSameProduct(t *testing.T) {
	rng := rand.New(rand.NewSource(5))
	for trial := 0; trial < 30; trial++ {
		n := 1 + rng.Intn(5)
		dims := make([]int, n+1)
		for i := range dims {
			dims[i] = 1 + rng.Intn(5)
		}
		mats := make([][][]int, n)
		for i := range mats {
			mats[i] = moreRandomMatrix(rng, dims[i], dims[i+1])
		}
		res, err := matrixchainmultiplication.MatrixChain(dims)
		if err != nil {
			t.Fatal(err)
		}
		pos := 0
		got := moreEvalParenthesization(t, res.Parenthesization, &pos, mats)
		want := mats[0]
		for _, m := range mats[1:] {
			want = moreNaiveMultiply(want, m)
		}
		if pos != len(res.Parenthesization) || !moreEqualMatrices(got, want) {
			t.Fatalf("dims %v: %s evaluates to a different product", dims, res.Parenthesization)
		}
	}
}

// moreEvalParenthesization evaluates strings like "((A1A2)A3)" with Strassen
// for every product. pos is the read position in s.
func moreEvalParenthesization(t *testing.T, s string, pos *int, mats [][][]int) [][]int {
	t.Helper()
	if s[*pos] == 'A' {
		*pos++
		idx := 0
		for *pos < len(s) && s[*pos] >= '0' && s[*pos] <= '9' {
			idx = idx*10 + int(s[*pos]-'0')
			*pos++
		}
		return mats[idx-1]
	}
	*pos++ // '('
	left := moreEvalParenthesization(t, s, pos, mats)
	right := moreEvalParenthesization(t, s, pos, mats)
	*pos++ // ')'
	product, err := strassen.Strassen(left, right)
	if err != nil {
		t.Fatal(err)
	}
	return product
}
