// Package sortcheck holds the contract that EVERY sort in algorithms/sorting
// must satisfy, so each algorithm's unit test can check it with one call
// instead of repeating the same table:
//
//   - the result is sorted ascending and is a permutation of the input;
//   - the input slice is never modified (the repo-wide "return a new slice"
//     rule);
//   - the result is never nil, even for a nil or empty input, so JSON
//     encodes it as [] like the shared fixtures.
//
// It is support code for tests, not a lesson. Being under internal/, it can
// only be imported by packages inside algorithms/sorting.
//
// Usage from a sort's own test file:
//
//	func TestContract(t *testing.T) { sortcheck.Contract(t, MergeSort[int]) }
//
// Author: Animesh Kumar Dubey
package sortcheck

import (
	"math/rand"
	"slices"
	"testing"
)

// Cases are small hand-picked inputs that hit the usual edge cases of a
// sorting algorithm: empty, one element, already sorted, reversed, many
// duplicates, negatives and all-equal keys.
var Cases = map[string][]int{
	"empty":          {},
	"single":         {7},
	"two reversed":   {2, 1},
	"already sorted": {1, 2, 3, 4, 5},
	"reverse sorted": {5, 4, 3, 2, 1},
	"duplicates":     {3, 1, 3, 2, 1, 3},
	"negatives":      {0, -5, 12, -1, 7, -5},
	"all equal":      {4, 4, 4, 4},
}

// Contract runs every check of the shared sorting contract against sortFn,
// one subtest per check.
func Contract(t *testing.T, sortFn func([]int) []int) {
	t.Helper()
	t.Run("table", func(t *testing.T) {
		for name, in := range Cases {
			want := slices.Clone(in)
			slices.Sort(want)
			if got := sortFn(in); !slices.Equal(got, want) {
				t.Errorf("%s: got %v, want %v", name, got, want)
			}
		}
	})
	t.Run("never mutates input", func(t *testing.T) {
		in := []int{3, 1, 2}
		_ = sortFn(in)
		if !slices.Equal(in, []int{3, 1, 2}) {
			t.Errorf("input was mutated to %v", in)
		}
	})
	t.Run("non-nil for empty input", func(t *testing.T) {
		if got := sortFn(nil); got == nil {
			t.Error("sort(nil) returned nil, want an empty slice")
		}
	})
	t.Run("random against stdlib", func(t *testing.T) {
		// Seeded, so a failure is reproducible.
		rng := rand.New(rand.NewSource(1))
		for trial := 0; trial < 200; trial++ {
			in := make([]int, rng.Intn(50))
			for i := range in {
				in[i] = rng.Intn(21) - 10 // small range forces many duplicates
			}
			want := slices.Clone(in)
			slices.Sort(want)
			if got := sortFn(in); !slices.Equal(got, want) {
				t.Fatalf("sort(%v) = %v", in, got)
			}
		}
	})
}

// Strings checks a generic sort instantiated for strings, to show that the
// algorithm only relies on cmp.Ordered and not on integer arithmetic.
func Strings(t *testing.T, sortFn func([]string) []string) {
	t.Helper()
	in := []string{"pear", "apple", "fig"}
	if got, want := sortFn(in), []string{"apple", "fig", "pear"}; !slices.Equal(got, want) {
		t.Errorf("sort(%v) = %v, want %v", in, got, want)
	}
}
