// Unit tests for pair_sum.go in the pairsum package.
//
// Author: Animesh Kumar Dubey

package pairsum

import (
	"slices"
	"testing"
)

func TestPairSum(t *testing.T) {
	cases := []struct {
		sorted []int
		target int
		want   []int
	}{
		{[]int{1, 2, 4, 7, 11, 15}, 15, []int{2, 4}},
		{[]int{1, 2, 3}, 7, []int{}},
		{[]int{}, 0, []int{}},
		{[]int{5}, 10, []int{}}, // one element cannot pair with itself
		{[]int{-3, -1, 0, 2, 5}, -1, []int{0, 3}},
		{[]int{2, 2, 3, 3}, 6, []int{2, 3}},
	}
	for _, c := range cases {
		got := PairSum(c.sorted, c.target)
		if got == nil || !slices.Equal(got, c.want) {
			t.Errorf("PairSum(%v, %d) = %#v, want %v", c.sorted, c.target, got, c.want)
		}
	}
}
