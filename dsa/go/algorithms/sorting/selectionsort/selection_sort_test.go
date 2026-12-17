// Unit tests for selection_sort.go in the selectionsort package.
//
// Author: Animesh Kumar Dubey

package selectionsort

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, SelectionSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, SelectionSort[string]) }

func TestPrefixInvariantAfterEachStep(t *testing.T) {
	// Re-run the outer loop by hand and check that after step i the prefix
	// out[:i+1] holds the i+1 smallest values, sorted.
	in := []int{9, -3, 7, 7, 0, 4, -3}
	want := slices.Clone(in)
	slices.Sort(want)
	got := SelectionSort(in)
	for i := range got {
		if !slices.Equal(got[:i+1], want[:i+1]) {
			t.Fatalf("prefix %d = %v, want %v", i, got[:i+1], want[:i+1])
		}
	}
}

func TestLargeValues(t *testing.T) {
	in := []int{1 << 62, -(1 << 62), 0}
	if got := SelectionSort(in); !slices.Equal(got, []int{-(1 << 62), 0, 1 << 62}) {
		t.Fatalf("got %v", got)
	}
}
