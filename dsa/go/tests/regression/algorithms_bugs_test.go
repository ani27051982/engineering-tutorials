//go:build regression

// Regression tests: algorithms bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"
	"time"

	"tutorials/dsa/algorithms/dynamicprogramming/fibonacci"
	"tutorials/dsa/algorithms/searching/binarysearch"
	"tutorials/dsa/algorithms/sorting/countingsort"
	"tutorials/dsa/algorithms/sorting/heapsort"
	"tutorials/dsa/algorithms/sorting/insertionsort"
	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/algorithms/sorting/quicksort"
)

// Named bug regressions for the algorithms. Each test is named after the bug
// it guards against: if one fails, the name tells you which mistake came
// back. A new algorithm adds its own algorithms_<algorithm>_bugs_test.go
// instead of editing this file.

// Bug: a quick sort that always picks the first (or last) element as pivot
// degenerates on already sorted input to O(n^2) time and O(n) recursion
// depth; in most languages that overflows the call stack.
func TestQuickSortOnTenThousandSortedElementsDoesNotDegrade(t *testing.T) {
	const n = 10_000
	sorted, reversed := make([]int, n), make([]int, n)
	for i := 0; i < n; i++ {
		sorted[i], reversed[i] = i, n-i
	}
	withDeadline(t, 5*time.Second, func() string {
		for _, in := range [][]int{sorted, reversed} {
			if got := quicksort.QuickSort(in); !slices.IsSorted(got) || len(got) != n {
				return "QuickSort produced an unsorted result"
			}
		}
		return ""
	})
}

// Bug: a two-way partition puts all keys equal to the pivot on one side, so
// an input of identical values is quadratic. Three-way partitioning fixes it.
func TestQuickSortOnManyEqualKeysDoesNotDegrade(t *testing.T) {
	in := make([]int, 200_000) // all zeros
	withDeadline(t, 5*time.Second, func() string {
		if got := quicksort.QuickSort(in); len(got) != len(in) {
			return "QuickSort lost elements"
		}
		return ""
	})
}

// Bug: a binary search that returns the first match it happens to hit
// instead of the leftmost one.
func TestBinarySearchReturnsLeftmostDuplicate(t *testing.T) {
	xs := make([]int, 1001)
	for i := 500; i < len(xs); i++ {
		xs[i] = 7 // the middle probe lands on a 7 that is not the first one
	}
	if got := binarysearch.BinarySearch(xs, 7); got != 500 {
		t.Fatalf("BinarySearch = %d, want 500", got)
	}
}

// Bug: computing Fibonacci in float64 (or a 32-bit int) silently loses
// precision; fib(70) is the largest value every language in the repo must
// reproduce exactly.
func TestFibonacci70IsExact(t *testing.T) {
	const want int64 = 190392490709135
	for name, fib := range map[string]func(int) (int64, error){
		"FibonacciMemo": fibonacci.FibonacciMemo, "FibonacciBottomUp": fibonacci.FibonacciBottomUp,
	} {
		if got, err := fib(70); err != nil || got != want {
			t.Errorf("%s(70) = %d, %v; want %d", name, got, err, want)
		}
	}
}

// Bug: an in-place sort hidden behind a "returns a new slice" API, which
// corrupts the caller's data.
func TestSortsDoNotMutateTheirInput(t *testing.T) {
	in := []int{5, 3, 9, 1}
	for name, sortFn := range map[string]func([]int) []int{
		"InsertionSort": insertionsort.InsertionSort[int], "MergeSort": mergesort.MergeSort[int],
		"QuickSort": quicksort.QuickSort[int], "HeapSort": heapsort.HeapSort[int],
		"CountingSort": countingsort.CountingSort,
	} {
		_ = sortFn(in)
		if !slices.Equal(in, []int{5, 3, 9, 1}) {
			t.Fatalf("%s mutated its input to %v", name, in)
		}
	}
}
