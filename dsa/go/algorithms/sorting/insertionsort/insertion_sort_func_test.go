// Unit tests for insertion_sort_func.go in the insertionsort package.
//
// Author: Animesh Kumar Dubey

package insertionsort

import (
	"cmp"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestFuncContract(t *testing.T) {
	sortcheck.Contract(t, func(xs []int) []int { return InsertionSortFunc(xs, cmp.Compare[int]) })
}

func TestFuncIsStable(t *testing.T) {
	type rec struct {
		key int
		tag string
	}
	in := []rec{{2, "d"}, {1, "c"}, {2, "b"}, {1, "a"}}
	want := []rec{{1, "c"}, {1, "a"}, {2, "d"}, {2, "b"}}
	got := InsertionSortFunc(in, func(a, b rec) int { return cmp.Compare(a.key, b.key) })
	if !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}
