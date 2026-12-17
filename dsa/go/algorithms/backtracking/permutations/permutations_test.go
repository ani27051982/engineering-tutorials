// Unit tests for permutations.go in the permutations package.
//
// Author: Animesh Kumar Dubey

package permutations

import (
	"reflect"
	"slices"
	"testing"
)

func TestPermutations(t *testing.T) {
	cases := []struct {
		in   []int
		want [][]int
	}{
		{[]int{}, [][]int{{}}},
		{nil, [][]int{{}}},
		{[]int{7}, [][]int{{7}}},
		{[]int{1, 2, 3}, [][]int{{1, 2, 3}, {1, 3, 2}, {2, 1, 3}, {2, 3, 1}, {3, 1, 2}, {3, 2, 1}}},
		{[]int{3, 1, 2}, [][]int{{3, 1, 2}, {3, 2, 1}, {1, 3, 2}, {1, 2, 3}, {2, 3, 1}, {2, 1, 3}}}, // index order, not sorted
		{[]int{1, 1, 2}, [][]int{{1, 1, 2}, {1, 2, 1}, {1, 1, 2}, {1, 2, 1}, {2, 1, 1}, {2, 1, 1}}}, // duplicates kept
	}
	for _, c := range cases {
		orig := slices.Clone(c.in)
		if got := Permutations(c.in); !reflect.DeepEqual(got, c.want) {
			t.Errorf("Permutations(%v) = %v, want %v", c.in, got, c.want)
		}
		if !slices.Equal(orig, c.in) {
			t.Errorf("input %v was modified", orig)
		}
	}
}

func TestPermutationsCount(t *testing.T) {
	if got := len(Permutations([]int{1, 2, 3, 4, 5, 6})); got != 720 {
		t.Errorf("6 items gave %d permutations, want 720", got)
	}
}
