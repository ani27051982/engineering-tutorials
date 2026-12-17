// Package heapsort implements heap sort with an implicit binary max-heap.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package heapsort

import "cmp"

// HeapSort builds a max-heap in the slice, then repeatedly swaps the maximum
// to the end and restores the heap on the shrinking prefix.
//
// Complexity: O(n log n) time in every case; O(1) extra space besides the
// output copy. Not stable.
func HeapSort[T cmp.Ordered](xs []T) []T {
	out := make([]T, len(xs)) // never nil, so callers can compare with []T{}
	copy(out, xs)
	n := len(out)
	// Heapify bottom-up: leaves (indices >= n/2) are already heaps.
	for i := n/2 - 1; i >= 0; i-- {
		siftDown(out, i, n)
	}
	for end := n - 1; end > 0; end-- {
		out[0], out[end] = out[end], out[0] // largest goes to its final place
		siftDown(out, 0, end)
	}
	return out
}

// siftDown moves a[i] down until the subtree rooted at i (within a[:n]) is a
// max-heap. Children of i are 2i+1 and 2i+2.
func siftDown[T cmp.Ordered](a []T, i, n int) {
	for {
		largest, l, r := i, 2*i+1, 2*i+2
		if l < n && a[l] > a[largest] {
			largest = l
		}
		if r < n && a[r] > a[largest] {
			largest = r
		}
		if largest == i {
			return
		}
		a[i], a[largest] = a[largest], a[i]
		i = largest
	}
}
