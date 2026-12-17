// Unit tests for bubble_sort.go in the bubblesort package.
//
// Author: Animesh Kumar Dubey

package bubblesort

import (
	"slices"
	"strings"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, BubbleSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, BubbleSort[string]) }

func TestSortedInputNeedsOnePass(t *testing.T) {
	// The early exit is what makes the best case O(n): without it a sorted
	// input of 100 elements would take 99 passes.
	in := make([]int, 100)
	for i := range in {
		in[i] = i
	}
	_, passes := bubbleSortCountingPasses(in, func(a, b int) int { return a - b })
	if passes != 1 {
		t.Fatalf("passes on sorted input = %d, want 1", passes)
	}
}

func TestReversedInputNeedsAllPasses(t *testing.T) {
	_, passes := bubbleSortCountingPasses([]int{4, 3, 2, 1}, func(a, b int) int { return a - b })
	if passes != 3 {
		t.Fatalf("passes on reversed input = %d, want 3", passes)
	}
}

func TestFuncIsStable(t *testing.T) {
	// Sort by length only: words of equal length must keep their order.
	in := []string{"pear", "fig", "kiwi", "yam", "plum"}
	byLen := func(a, b string) int { return len(a) - len(b) }
	want := []string{"fig", "yam", "pear", "kiwi", "plum"}
	if got := BubbleSortFunc(in, byLen); !slices.Equal(got, want) {
		t.Fatalf("BubbleSortFunc = %v, want %v", got, want)
	}
}

func TestFuncDescendingComparator(t *testing.T) {
	desc := func(a, b string) int { return strings.Compare(b, a) }
	if got := BubbleSortFunc([]string{"b", "c", "a"}, desc); !slices.Equal(got, []string{"c", "b", "a"}) {
		t.Fatalf("got %v", got)
	}
}

func TestFuncEmptyIsNonNil(t *testing.T) {
	if got := BubbleSortFunc[int](nil, func(a, b int) int { return a - b }); got == nil || len(got) != 0 {
		t.Fatalf("got %#v, want empty non-nil slice", got)
	}
}
