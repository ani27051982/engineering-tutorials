//go:build regression

// Regression tests: algorithms dynamicprogramming more bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/dynamicprogramming/editdistance"
	"tutorials/dsa/algorithms/dynamicprogramming/knapsack"
	"tutorials/dsa/algorithms/dynamicprogramming/longestincreasingsubsequence"
	"tutorials/dsa/algorithms/dynamicprogramming/matrixchainmultiplication"
)

// Named bug regressions for the newer dynamic-programming lessons (LIS, edit
// distance, matrix chain) and the 0/1 knapsack. Each test is named after the bug it guards.

// Bug: a non-strict comparison (or an upper bound in patience sorting) lets
// equal values extend the subsequence.
func TestMoreLISIsStrictOnEqualValues(t *testing.T) {
	in := []int{7, 7, 7, 7}
	if got := longestincreasingsubsequence.LISLength(in); got != 1 {
		t.Errorf("LISLength(%v) = %d, want 1", in, got)
	}
	if got := longestincreasingsubsequence.LISSequence(in); !slices.Equal(got, []int{7}) {
		t.Errorf("LISSequence(%v) = %v, want [7]", in, got)
	}
}

// Bug: reconstructing the subsequence from the patience piles returns a
// valid but different LIS from the canonical one.
func TestMoreLISSequenceIsNotThePatienceReconstruction(t *testing.T) {
	got := longestincreasingsubsequence.LISSequence([]int{10, 9, 2, 5, 3, 7, 101, 18})
	if !slices.Equal(got, []int{2, 5, 7, 101}) {
		t.Errorf("got %v, want [2 5 7 101] (not [2 3 7 18])", got)
	}
}

// Bug: the first row/column of the table is left at 0 instead of 0..n.
func TestMoreEditDistanceInitialisesEmptyPrefixes(t *testing.T) {
	if got := editdistance.EditDistance("", "abc"); got != 3 {
		t.Errorf(`EditDistance("", "abc") = %d, want 3`, got)
	}
	if got := editdistance.EditDistance("abcd", ""); got != 4 {
		t.Errorf(`EditDistance("abcd", "") = %d, want 4`, got)
	}
}

// Bug: a substitution charged as delete + insert (2), or a case-insensitive
// comparison.
func TestMoreEditDistanceSubstitutionCostsOneAndIsCaseSensitive(t *testing.T) {
	if got := editdistance.EditDistance("a", "b"); got != 1 {
		t.Errorf(`EditDistance("a", "b") = %d, want 1`, got)
	}
	if got := editdistance.EditDistance("A", "a"); got != 1 {
		t.Errorf(`EditDistance("A", "a") = %d, want 1`, got)
	}
}

// Bug: keeping the LAST minimising split (<=) instead of the first gives a
// different but equally cheap parenthesisation.
func TestMoreMatrixChainKeepsTheFirstMinimisingSplit(t *testing.T) {
	cases := map[string][]int{
		"(A1(A2A3))":     {10, 10, 10, 10},
		"(A1(A2(A3A4)))": {2, 2, 2, 2, 2},
	}
	for want, dims := range cases {
		got, err := matrixchainmultiplication.MatrixChain(dims)
		if err != nil || got.Parenthesization != want {
			t.Errorf("MatrixChain(%v) = %+v, %v; want %q", dims, got, err, want)
		}
	}
}

// Bug: off-by-one between the dims index and the matrix index; the shared
// dimension of split k is dims[k].
func TestMoreMatrixChainUsesTheSharedDimensionOfTheSplit(t *testing.T) {
	got, err := matrixchainmultiplication.MatrixChain([]int{40, 20, 30, 10, 30})
	if err != nil || got.Cost != 26000 || got.Parenthesization != "((A1(A2A3))A4)" {
		t.Errorf("got %+v, %v; want 26000 ((A1(A2A3))A4)", got, err)
	}
}

// Bug: a 32-bit table wraps the total of two items worth 2e9 each and answers
// 2e9, the value of one item.
func TestMoreKnapsackTotalAbove32Bits(t *testing.T) {
	got, err := knapsack.Knapsack([]int{1, 1}, []int{2_000_000_000, 2_000_000_000}, 2)
	if err != nil || got != 4_000_000_000 {
		t.Errorf("got %d, %v; want 4000000000", got, err)
	}
}

// Bug: a split that costs 2^66 wraps to 0 and is chosen as the cheapest.
func TestMoreMatrixChainOverflowingSplitIsNotChosen(t *testing.T) {
	got, err := matrixchainmultiplication.MatrixChain([]int{1, 4_194_304, 4_194_304, 4_194_304})
	if err != nil || got.Cost != 35_184_372_088_832 || got.Parenthesization != "((A1A2)A3)" {
		t.Errorf("got %+v, %v; want 35184372088832 ((A1A2)A3)", got, err)
	}
}
