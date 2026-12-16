package twopointers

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

func TestIsPalindrome(t *testing.T) {
	cases := map[string]bool{
		"A man, a plan, a canal: Panama": true,
		"race a car":                     false,
		"":                               true,
		" ":                              true,
		"No 'x' in Nixon":                true,
		"ab":                             false,
		"0P":                             false, // digits and letters are distinct
		"été":                            true,  // non-ASCII skipped: compares "t" only
	}
	for text, want := range cases {
		if got := IsPalindrome(text); got != want {
			t.Errorf("IsPalindrome(%q) = %v, want %v", text, got, want)
		}
	}
}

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
