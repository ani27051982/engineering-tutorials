//go:build regression

// Regression tests: algorithms sorting bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"math"
	"slices"
	"testing"
	"time"

	"tutorials/dsa/algorithms/sorting/bubblesort"
	"tutorials/dsa/algorithms/sorting/bucketsort"
	"tutorials/dsa/algorithms/sorting/countingsort"
	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/algorithms/sorting/radixsort"
	"tutorials/dsa/algorithms/sorting/timsort"
)

// Named bug tests for the sorting lessons added by the CORE part.

// Dividing by max - min instead of max - min + 1 sends the maximum to bucket
// n, one past the end (and divides by zero when all keys are equal).
func TestCoreBucketSortMaximumLandsInLastBucket(t *testing.T) {
	for _, in := range [][]int{{3, 9, 1, 9}, {5, 5, 5}, {-1_000_000_000, 1_000_000_000}} {
		want := slices.Clone(in)
		slices.Sort(want)
		if got := bucketsort.BucketSort(in); !slices.Equal(got, want) {
			t.Errorf("BucketSort(%v) = %v, want %v", in, got, want)
		}
	}
}

// Computing (key - min) * n or max - min in int wraps for keys that are far
// apart: bucket sort got a negative bucket index, radix sort a negative digit.
func TestCoreBucketAndRadixSortWideKeysDoNotOverflow(t *testing.T) {
	in := []int{math.MaxInt, -3, math.MinInt, 4_000_000_000_000_000_000, 0, -4_000_000_000_000_000_000}
	want := []int{math.MinInt, -4_000_000_000_000_000_000, -3, 0, 4_000_000_000_000_000_000, math.MaxInt}
	if got := bucketsort.BucketSort(in); !slices.Equal(got, want) {
		t.Errorf("BucketSort = %v, want %v", got, want)
	}
	if got := radixsort.RadixSort(in); !slices.Equal(got, want) {
		t.Errorf("RadixSort = %v, want %v", got, want)
	}
}

// Taking digits of negative keys directly (-45 % 10 == -5 in Go) or
// forgetting the shift by the minimum mis-sorts negatives or panics.
func TestCoreRadixSortNegativeNumbers(t *testing.T) {
	in := []int{-45, 170, -802, 0, 24, -2, 66, -45}
	want := []int{-802, -45, -45, -2, 0, 24, 66, 170}
	if got := radixsort.RadixSort(in); !slices.Equal(got, want) {
		t.Fatalf("RadixSort(%v) = %v, want %v", in, got, want)
	}
	records := []coreSortRecord{{-5, "d"}, {-15, "c"}, {-5, "b"}, {-15, "a"}}
	wantRecords := []coreSortRecord{{-15, "c"}, {-15, "a"}, {-5, "d"}, {-5, "b"}}
	if got := radixsort.RadixSortByKey(records, coreRecordKey); !slices.Equal(got, wantRecords) {
		t.Fatalf("RadixSortByKey = %v, want %v", got, wantRecords)
	}
}

// Reversing a run like 5d 5c 4b 4a as if it were strictly descending swaps
// the equal keys. 70 records also force real merges between runs.
func TestCoreTimSortDoesNotReverseNonStrictDescendingRun(t *testing.T) {
	var records []coreSortRecord
	for key := 34; key >= 0; key-- {
		records = append(records, coreSortRecord{key, "z"}, coreSortRecord{key, "a"})
	}
	want := slices.Clone(records)
	slices.SortStableFunc(want, coreByKey)
	if got := timsort.TimSortFunc(records, coreByKey); !slices.Equal(got, want) {
		t.Fatalf("TimSortFunc lost stability:\n got %v\nwant %v", got, want)
	}
}

// Placing elements left to right with each key's END position reverses every
// group of equal keys.
func TestCoreCountingSortByKeyIsStable(t *testing.T) {
	records := []coreSortRecord{{2, "z"}, {1, "y"}, {2, "x"}, {1, "w"}, {2, "v"}}
	want := []coreSortRecord{{1, "y"}, {1, "w"}, {2, "z"}, {2, "x"}, {2, "v"}}
	if got := countingsort.CountingSortByKey(records, coreRecordKey); !slices.Equal(got, want) {
		t.Fatalf("CountingSortByKey = %v, want %v", got, want)
	}
}

// A merge that takes from the right half on ties breaks stability.
func TestCoreMergeSortFuncTakesLeftOnTie(t *testing.T) {
	records := []coreSortRecord{{1, "z"}, {1, "y"}, {1, "x"}, {0, "w"}}
	want := []coreSortRecord{{0, "w"}, {1, "z"}, {1, "y"}, {1, "x"}}
	if got := mergesort.MergeSortFunc(records, coreByKey); !slices.Equal(got, want) {
		t.Fatalf("MergeSortFunc = %v, want %v", got, want)
	}
}

// Without the early exit, bubble sort on sorted input is O(n^2): 10^10
// comparisons here instead of 10^5.
func TestCoreBubbleSortStopsEarlyOnSortedInput(t *testing.T) {
	in := make([]int, 100_000)
	for i := range in {
		in[i] = i
	}
	withDeadline(t, 5*time.Second, func() string {
		if !slices.Equal(bubblesort.BubbleSort(in), in) {
			return "BubbleSort changed a sorted slice"
		}
		return ""
	})
}
