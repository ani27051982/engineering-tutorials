// Unit tests for merge_sort_func.go in the mergesort package.
//
// Author: Animesh Kumar Dubey

package mergesort

import (
	"cmp"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestFuncContract(t *testing.T) {
	sortcheck.Contract(t, func(xs []int) []int { return MergeSortFunc(xs, cmp.Compare[int]) })
}

func TestFuncIsStable(t *testing.T) {
	type rec struct {
		key int
		tag string
	}
	// Tags inside each equal-key group are in descending order, so a sort
	// that compared whole records would reorder them.
	in := []rec{{1, "z"}, {0, "y"}, {1, "x"}, {0, "w"}, {1, "v"}}
	want := []rec{{0, "y"}, {0, "w"}, {1, "z"}, {1, "x"}, {1, "v"}}
	got := MergeSortFunc(in, func(a, b rec) int { return cmp.Compare(a.key, b.key) })
	if !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}
