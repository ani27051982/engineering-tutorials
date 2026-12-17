//go:build integration

// Integration tests: algorithms more quickselect sorting.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	inversions "tutorials/dsa/algorithms/divideandconquer/mergesort"
	"tutorials/dsa/algorithms/divideandconquer/quickselect"
	"tutorials/dsa/algorithms/sorting/mergesort"
)

// Quickselect's k-th smallest equals element k-1 of the sorting lesson's
// merge sort, for every k, on seeded random inputs with many duplicates.
func TestMoreQuickselectAgreesWithSorting(t *testing.T) {
	for seed := int64(1); seed <= 60; seed++ {
		in := randomInts(seed, int(seed%25)+1, 12)
		sorted := mergesort.MergeSort(in)
		for k := 1; k <= len(in); k++ {
			got, err := quickselect.Quickselect(in, k)
			if err != nil || got != sorted[k-1] {
				t.Fatalf("seed %d: Quickselect(%v, %d) = %d, %v; sorted[%d] = %d", seed, in, k, got, err, k-1, sorted[k-1])
			}
		}
	}
}

// The inversion-counting merge sort sorts exactly like the sorting lesson,
// and its count equals the number of adjacent swaps insertion-style bubble
// passes make (counted directly here).
func TestMoreInversionCountMatchesSortingAndSwapCount(t *testing.T) {
	for seed := int64(1); seed <= 60; seed++ {
		in := randomInts(seed, int(seed%40), 20)
		got := inversions.MergeSortCountInversions(in)
		if !slices.Equal(got.Sorted, mergesort.MergeSort(in)) {
			t.Fatalf("seed %d: sorted output differs from sorting/mergesort", seed)
		}
		work, swaps := slices.Clone(in), 0
		for i := 1; i < len(work); i++ { // insertion sort, one adjacent swap per inversion
			for j := i; j > 0 && work[j-1] > work[j]; j-- {
				work[j-1], work[j] = work[j], work[j-1]
				swaps++
			}
		}
		if got.Inversions != swaps {
			t.Fatalf("seed %d: %v has %d inversions, insertion sort made %d swaps", seed, in, got.Inversions, swaps)
		}
	}
}
