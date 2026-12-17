// Unit tests for merge_sort.go in the mergesort package.
//
// Author: Animesh Kumar Dubey

package mergesort

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, MergeSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, MergeSort[string]) }

func TestMergeCombinesTwoSortedSlices(t *testing.T) {
	if got := merge([]int{1, 3, 5}, []int{2, 3, 6}); !slices.Equal(got, []int{1, 2, 3, 3, 5, 6}) {
		t.Fatalf("merge = %v", got)
	}
	if got := merge([]int{}, []int{1}); !slices.Equal(got, []int{1}) {
		t.Fatalf("merge with an empty side = %v", got)
	}
}
