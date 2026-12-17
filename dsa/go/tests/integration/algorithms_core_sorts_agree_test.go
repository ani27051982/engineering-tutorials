//go:build integration

// Integration tests: algorithms core sorts agree.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"cmp"
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/bubblesort"
	"tutorials/dsa/algorithms/sorting/bucketsort"
	"tutorials/dsa/algorithms/sorting/countingsort"
	"tutorials/dsa/algorithms/sorting/heapsort"
	"tutorials/dsa/algorithms/sorting/insertionsort"
	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/algorithms/sorting/quicksort"
	"tutorials/dsa/algorithms/sorting/radixsort"
	"tutorials/dsa/algorithms/sorting/selectionsort"
	"tutorials/dsa/algorithms/sorting/shellsort"
	"tutorials/dsa/algorithms/sorting/timsort"
)

// coreElevenSorts lists every sorting lesson.
var coreElevenSorts = map[string]func([]int) []int{
	"BubbleSort":    bubblesort.BubbleSort[int],
	"SelectionSort": selectionsort.SelectionSort[int],
	"InsertionSort": insertionsort.InsertionSort[int],
	"MergeSort":     mergesort.MergeSort[int],
	"QuickSort":     quicksort.QuickSort[int],
	"HeapSort":      heapsort.HeapSort[int],
	"CountingSort":  countingsort.CountingSort,
	"RadixSort":     radixsort.RadixSort,
	"BucketSort":    bucketsort.BucketSort,
	"ShellSort":     shellsort.ShellSort[int],
	"TimSort":       timsort.TimSort[int],
}

// TestCoreAllElevenSortsAgree feeds the same seeded random inputs (various
// lengths, small and wide value ranges, negatives, many duplicates) to all
// eleven sorts: every output must be identical and equal to slices.Sort.
func TestCoreAllElevenSortsAgree(t *testing.T) {
	rng := rand.New(rand.NewSource(2024))
	for trial := 0; trial < 150; trial++ {
		n := rng.Intn(200)
		span := []int{3, 50, 10_000}[trial%3] // few distinct values .. wide
		in := make([]int, n)
		for i := range in {
			in[i] = rng.Intn(2*span+1) - span
		}
		want := slices.Clone(in)
		slices.Sort(want)
		for name, sortFn := range coreElevenSorts {
			if got := sortFn(in); !slices.Equal(got, want) {
				t.Fatalf("trial %d: %s disagrees on %v", trial, name, in)
			}
		}
	}
}

// coreRecord is a key plus its original position, to check stability.
type coreRecord struct{ key, pos int }

// TestCoreStableSortsAgreeOnRecords checks that the six stable record APIs
// give exactly slices.SortStableFunc's order on seeded random records with
// many equal keys.
func TestCoreStableSortsAgreeOnRecords(t *testing.T) {
	byKey := func(a, b coreRecord) int { return cmp.Compare(a.key, b.key) }
	key := func(r coreRecord) int { return r.key }
	stable := map[string]func([]coreRecord) []coreRecord{
		"BubbleSortFunc":    func(r []coreRecord) []coreRecord { return bubblesort.BubbleSortFunc(r, byKey) },
		"InsertionSortFunc": func(r []coreRecord) []coreRecord { return insertionsort.InsertionSortFunc(r, byKey) },
		"MergeSortFunc":     func(r []coreRecord) []coreRecord { return mergesort.MergeSortFunc(r, byKey) },
		"TimSortFunc":       func(r []coreRecord) []coreRecord { return timsort.TimSortFunc(r, byKey) },
		"CountingSortByKey": func(r []coreRecord) []coreRecord { return countingsort.CountingSortByKey(r, key) },
		"RadixSortByKey":    func(r []coreRecord) []coreRecord { return radixsort.RadixSortByKey(r, key) },
		"BucketSortByKey":   func(r []coreRecord) []coreRecord { return bucketsort.BucketSortByKey(r, key) },
	}
	rng := rand.New(rand.NewSource(77))
	for trial := 0; trial < 100; trial++ {
		in := make([]coreRecord, rng.Intn(150))
		for i := range in {
			in[i] = coreRecord{key: rng.Intn(21) - 10, pos: i}
		}
		want := slices.Clone(in)
		slices.SortStableFunc(want, byKey)
		for name, sortFn := range stable {
			if got := sortFn(in); !slices.Equal(got, want) {
				t.Fatalf("trial %d: %s is not the stable order", trial, name)
			}
		}
	}
}
