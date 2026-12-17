// Unit tests for binary_search.go in the binarysearch package.
//
// Author: Animesh Kumar Dubey

package binarysearch

import "testing"

func TestBinarySearchAndLowerBound(t *testing.T) {
	cases := []struct {
		name           string
		xs             []int
		target         int
		wantIndex      int
		wantLowerBound int
	}{
		{"empty", []int{}, 3, -1, 0},
		{"single hit", []int{3}, 3, 0, 0},
		{"single miss above", []int{3}, 4, -1, 1},
		{"first", []int{1, 3, 5, 7, 9}, 1, 0, 0},
		{"last", []int{1, 3, 5, 7, 9}, 9, 4, 4},
		{"missing middle", []int{1, 3, 5, 7, 9}, 6, -1, 3},
		{"below range", []int{1, 3, 5}, -10, -1, 0},
		{"above range", []int{1, 3, 5}, 10, -1, 3},
		{"leftmost duplicate", []int{1, 2, 2, 2, 3}, 2, 1, 1},
		{"all duplicates", []int{5, 5, 5, 5}, 5, 0, 0},
	}
	for _, c := range cases {
		if got := BinarySearch(c.xs, c.target); got != c.wantIndex {
			t.Errorf("%s: BinarySearch = %d, want %d", c.name, got, c.wantIndex)
		}
		if got := LowerBound(c.xs, c.target); got != c.wantLowerBound {
			t.Errorf("%s: LowerBound = %d, want %d", c.name, got, c.wantLowerBound)
		}
	}
}

func TestSearchRotated(t *testing.T) {
	xs := []int{4, 5, 6, 7, 0, 1, 2}
	for i, x := range xs {
		if got := SearchRotated(xs, x); got != i {
			t.Errorf("SearchRotated(%d) = %d, want %d", x, got, i)
		}
	}
	for _, missing := range []int{3, -1, 8} {
		if got := SearchRotated(xs, missing); got != -1 {
			t.Errorf("SearchRotated(%d) = %d, want -1", missing, got)
		}
	}
	if SearchRotated([]int{}, 1) != -1 || SearchRotated([]int{1, 2, 3}, 3) != 2 {
		t.Error("edge cases: empty or unrotated input")
	}
}
