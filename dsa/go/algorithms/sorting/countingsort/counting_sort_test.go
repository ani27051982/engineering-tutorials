// Unit tests for counting_sort.go in the countingsort package.
//
// Author: Animesh Kumar Dubey

package countingsort

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, CountingSort) }

func TestNegativeOffset(t *testing.T) {
	// The whole range is negative: counts must be indexed by x - min.
	if got := CountingSort([]int{-3, -10, -3, -7}); !slices.Equal(got, []int{-10, -7, -3, -3}) {
		t.Fatalf("CountingSort = %v", got)
	}
}
