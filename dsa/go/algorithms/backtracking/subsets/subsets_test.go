// Unit tests for subsets.go in the subsets package.
//
// Author: Animesh Kumar Dubey

package subsets

import (
	"reflect"
	"slices"
	"testing"
)

func TestSubsets(t *testing.T) {
	cases := []struct {
		in   []int
		want [][]int
	}{
		{[]int{}, [][]int{{}}},
		{nil, [][]int{{}}},
		{[]int{5}, [][]int{{}, {5}}},
		{[]int{1, 2, 3}, [][]int{{}, {1}, {1, 2}, {1, 2, 3}, {1, 3}, {2}, {2, 3}, {3}}},
		{[]int{2, 2}, [][]int{{}, {2}, {2, 2}, {2}}}, // duplicates kept
	}
	for _, c := range cases {
		orig := slices.Clone(c.in)
		if got := Subsets(c.in); !reflect.DeepEqual(got, c.want) {
			t.Errorf("Subsets(%v) = %v, want %v", c.in, got, c.want)
		}
		if !slices.Equal(orig, c.in) {
			t.Errorf("input %v was modified", orig)
		}
	}
}

// Changing one emitted subset must not change another (copies, not views).
func TestSubsetsAreIndependentCopies(t *testing.T) {
	got := Subsets([]int{1, 2, 3})
	got[2][0] = 99 // [1 2]
	if got[3][0] != 1 {
		t.Errorf("subsets share memory: %v", got)
	}
	if len(Subsets(make([]int, 10))) != 1024 {
		t.Error("10 items must give 1024 subsets")
	}
}
