// Unit tests for single_number.go in the singlenumber package.
//
// Author: Animesh Kumar Dubey

package singlenumber

import (
	"errors"
	"testing"
)

func TestSingleNumber(t *testing.T) {
	cases := []struct {
		nums []int
		want int
	}{
		{[]int{2, 2, 1}, 1},
		{[]int{4, 1, 2, 1, 2}, 4},
		{[]int{7}, 7},
		{[]int{-1, 3, 3}, -1},
		{[]int{0, 5, 5}, 0},
		{[]int{2147483647, -2147483647, 2147483647}, -2147483647},
	}
	for _, c := range cases {
		if got, err := SingleNumber(c.nums); err != nil || got != c.want {
			t.Errorf("SingleNumber(%v) = %d, %v; want %d", c.nums, got, err, c.want)
		}
	}
	if _, err := SingleNumber(nil); !errors.Is(err, ErrEmpty) {
		t.Errorf("SingleNumber(nil) error = %v", err)
	}
}
