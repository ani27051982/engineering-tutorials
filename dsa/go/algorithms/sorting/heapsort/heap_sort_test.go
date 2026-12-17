// Unit tests for heap_sort.go in the heapsort package.
//
// Author: Animesh Kumar Dubey

package heapsort

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, HeapSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, HeapSort[string]) }

// TestSiftDownRestoresMaxHeap checks the heap property a[i] >= a[child] after
// heapifying, the invariant the sort phase relies on.
func TestSiftDownRestoresMaxHeap(t *testing.T) {
	a := []int{3, 9, 2, 7, 8, 1, 6, 5}
	for i := len(a)/2 - 1; i >= 0; i-- {
		siftDown(a, i, len(a))
	}
	for i := range a {
		for _, c := range []int{2*i + 1, 2*i + 2} {
			if c < len(a) && a[c] > a[i] {
				t.Fatalf("heap property broken at %d in %v", i, a)
			}
		}
	}
	if a[0] != 9 {
		t.Fatalf("root = %d, want the maximum 9", a[0])
	}
}
