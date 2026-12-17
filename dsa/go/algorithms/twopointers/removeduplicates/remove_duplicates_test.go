// Unit tests for remove_duplicates.go in the removeduplicates package.
//
// Author: Animesh Kumar Dubey

package removeduplicates

import (
	"slices"
	"testing"
)

func TestRemoveDuplicates(t *testing.T) {
	cases := [][2][]int{
		{{1, 1, 2}, {1, 2}},
		{{}, {}},
		{{0, 0, 1, 1, 1, 2, 2, 3, 3, 4}, {0, 1, 2, 3, 4}},
		{{-1, -1, -1}, {-1}},
	}
	for _, c := range cases {
		in := slices.Clone(c[0])
		got := RemoveDuplicates(in)
		if got == nil || !slices.Equal(got, c[1]) {
			t.Errorf("RemoveDuplicates(%v) = %v", c[0], got)
		}
		if !slices.Equal(in, c[0]) {
			t.Errorf("input was modified to %v", in)
		}
	}
	if got := RemoveDuplicates([]string{"a", "a", "b"}); !slices.Equal(got, []string{"a", "b"}) {
		t.Errorf("strings: %v", got)
	}
}
