// Unit tests for max_area.go in the containerwithmostwater package.
//
// Author: Animesh Kumar Dubey

package containerwithmostwater

import "testing"

func TestMaxArea(t *testing.T) {
	cases := []struct {
		heights []int
		want    int
	}{
		{[]int{1, 8, 6, 2, 5, 4, 8, 3, 7}, 49},
		{[]int{1, 1}, 1},
		{[]int{4, 3, 2, 1, 4}, 16},
		{[]int{1, 2, 1}, 2},
		{[]int{2}, 0},
		{[]int{}, 0},
	}
	for _, c := range cases {
		if got := MaxArea(c.heights); got != c.want {
			t.Errorf("MaxArea(%v) = %d, want %d", c.heights, got, c.want)
		}
	}
}
