// Unit tests for quick_sort.go in the quicksort package.
//
// Author: Animesh Kumar Dubey

package quicksort

import (
	"math/bits"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, QuickSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, QuickSort[string]) }

// TestQuickSortRecursionDepthIsLogarithmic is a white-box check of the
// "recurse on the smaller side" rule.
func TestQuickSortRecursionDepthIsLogarithmic(t *testing.T) {
	const n = 1 << 14
	inputs := map[string][]int{"sorted": make([]int, n), "all equal": make([]int, n), "reversed": make([]int, n)}
	for i := 0; i < n; i++ {
		inputs["sorted"][i] = i
		inputs["reversed"][i] = n - i
	}
	limit := bits.Len(uint(n)) + 1 // log2(n) + 1 levels at most
	for name, a := range inputs {
		if depth := quickSort(a, 0, len(a)-1, 1); depth > limit {
			t.Errorf("%s: depth %d exceeds %d", name, depth, limit)
		}
		if !slices.IsSorted(a) {
			t.Errorf("%s: not sorted", name)
		}
	}
}

func TestMedianOfThree(t *testing.T) {
	for _, c := range []struct {
		a    []int
		want int
	}{
		{[]int{1, 2, 3}, 2}, {[]int{3, 2, 1}, 2}, {[]int{2, 3, 1}, 2},
		{[]int{1, 3, 2}, 2}, {[]int{5, 5, 1}, 5}, {[]int{9, 0, 0}, 0},
	} {
		if got := medianOfThree(c.a, 0, 2); got != c.want {
			t.Errorf("medianOfThree(%v) = %d, want %d", c.a, got, c.want)
		}
	}
}

func TestPartition3(t *testing.T) {
	a := []int{5, 1, 5, 9, 3, 5, 7}
	lt, gt := partition3(a, 0, len(a)-1, 5)
	for i, x := range a {
		switch {
		case i < lt && x >= 5, i >= lt && i <= gt && x != 5, i > gt && x <= 5:
			t.Fatalf("partition3 = %v with lt=%d gt=%d breaks the invariant at %d", a, lt, gt, i)
		}
	}
	if gt-lt+1 != 3 {
		t.Fatalf("expected the three 5s in the middle, got lt=%d gt=%d", lt, gt)
	}
}
