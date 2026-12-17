//go:build integration

// Integration tests: algorithms more subsets bitmask.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/backtracking/nqueens"
	"tutorials/dsa/algorithms/backtracking/permutations"
	"tutorials/dsa/algorithms/backtracking/subsets"
	"tutorials/dsa/algorithms/bitmanipulation/bitmasksubsets"
)

// moreCanonicalSubsets sorts a list of subsets so two generators that
// produce the same subsets in different orders compare equal.
func moreCanonicalSubsets(sets [][]int) [][]int {
	out := make([][]int, len(sets))
	for i, s := range sets {
		out[i] = slices.Clone(s)
	}
	slices.SortFunc(out, slices.Compare[[]int])
	return out
}

// Backtracking subsets and bit-mask subsets are the same 2^n subsets (as a
// multiset, duplicates included), only in a different order; each subset
// keeps the input order of its elements in both.
func TestMoreBacktrackingSubsetsAgreeWithBitmaskSubsets(t *testing.T) {
	for seed := int64(1); seed <= 40; seed++ {
		items := randomInts(seed, int(seed%9), 5) // small span: duplicates
		bt := subsets.Subsets(items)
		bm, err := bitmasksubsets.BitmaskSubsets(items)
		if err != nil {
			t.Fatal(err)
		}
		if len(bt) != 1<<len(items) || len(bm) != len(bt) {
			t.Fatalf("seed %d: %d and %d subsets, want %d", seed, len(bt), len(bm), 1<<len(items))
		}
		got, want := moreCanonicalSubsets(bt), moreCanonicalSubsets(bm)
		for i := range got {
			if !slices.Equal(got[i], want[i]) {
				t.Fatalf("seed %d: subset lists differ for %v", seed, items)
			}
		}
	}
}

// Every N-queens solution is a permutation of 0..n-1 (one queen per
// column), so filtering all permutations by the diagonal rule must give
// exactly the N-queens solutions, in the same lexicographic order.
func TestMoreNQueensAreTheDiagonalSafePermutations(t *testing.T) {
	for n := 0; n <= 7; n++ {
		cols := make([]int, n)
		for i := range cols {
			cols[i] = i
		}
		want := [][]int{}
		for _, p := range permutations.Permutations(cols) {
			safe := true
			for r1 := 0; r1 < n && safe; r1++ {
				for r2 := r1 + 1; r2 < n; r2++ {
					if d := p[r1] - p[r2]; d == r2-r1 || d == r1-r2 {
						safe = false
						break
					}
				}
			}
			if safe {
				want = append(want, p)
			}
		}
		got, err := nqueens.NQueensSolutions(n)
		if err != nil || len(got) != len(want) {
			t.Fatalf("n=%d: %d solutions, %v; want %d", n, len(got), err, len(want))
		}
		for i := range got {
			if !slices.Equal(got[i], want[i]) {
				t.Fatalf("n=%d: solution %d is %v, want %v", n, i, got[i], want[i])
			}
		}
	}
}
