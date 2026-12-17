// Unit tests for max_sum_subarray.go in the maxsumsubarray package.
//
// Author: Animesh Kumar Dubey

package maxsumsubarray

import (
	"errors"
	"testing"
)

func TestMaxSumSubarray(t *testing.T) {
	cases := []struct {
		nums []int
		k    int
		want int
	}{
		{[]int{2, 1, 5, 1, 3, 2}, 3, 9},
		{[]int{4}, 1, 4},
		{[]int{1, 2, 3}, 3, 6},
		{[]int{-3, -7, -2, -9}, 2, -9}, // best is negative, not 0
		{[]int{-7}, 1, -7},
		{[]int{1, 1, 1, 10}, 2, 11}, // the last window must be checked
		{[]int{5, -10, 6, 6}, 1, 6},
	}
	for _, c := range cases {
		if got, err := MaxSumSubarray(c.nums, c.k); err != nil || got != c.want {
			t.Errorf("MaxSumSubarray(%v, %d) = %d, %v; want %d", c.nums, c.k, got, err, c.want)
		}
	}
}

func TestMaxSumSubarrayErrors(t *testing.T) {
	for _, c := range []struct {
		nums []int
		k    int
	}{{[]int{1, 2}, 0}, {[]int{1, 2}, 3}, {nil, 1}, {[]int{1}, -1}} {
		if _, err := MaxSumSubarray(c.nums, c.k); !errors.Is(err, ErrWindowOutOfRange) {
			t.Errorf("MaxSumSubarray(%v, %d) error = %v", c.nums, c.k, err)
		}
	}
}
