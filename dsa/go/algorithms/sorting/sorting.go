// Package sorting implements five classic sorting algorithms.
//
// Every function returns a NEW sorted slice and never modifies its input.
// That costs O(n) extra memory but means callers can pass a slice they still
// need, which is the contract shared by every language in the repo.
//
//	| Algorithm      | Best       | Average    | Worst      | Extra space | Stable |
//	|----------------|------------|------------|------------|-------------|--------|
//	| InsertionSort  | O(n)       | O(n^2)     | O(n^2)     | O(1)*       | yes    |
//	| MergeSort      | O(n log n) | O(n log n) | O(n log n) | O(n)        | yes    |
//	| QuickSort      | O(n log n) | O(n log n) | O(n^2)**   | O(log n)*   | no     |
//	| HeapSort       | O(n log n) | O(n log n) | O(n log n) | O(1)*       | no     |
//	| CountingSort   | O(n + k)   | O(n + k)   | O(n + k)   | O(n + k)    | yes    |
//
// (*) besides the output copy. (**) made very unlikely by median-of-three
// pivots and three-way partitioning.
package sorting

import "cmp"

// clone returns a copy of xs that is never nil, so callers can always compare
// the result with an empty slice literal.
func clone[T any](xs []T) []T {
	out := make([]T, len(xs))
	copy(out, xs)
	return out
}

// InsertionSort sorts by growing a sorted prefix one element at a time,
// sliding each new element left past every larger one.
//
// It is the fastest choice for tiny or nearly sorted inputs: on sorted input
// the inner loop never runs, giving O(n).
//
// Complexity: O(n^2) time worst/average, O(n) best; O(1) extra space.
func InsertionSort[T cmp.Ordered](xs []T) []T {
	out := clone(xs)
	// Invariant: out[:i] is sorted.
	for i := 1; i < len(out); i++ {
		x := out[i]
		j := i - 1
		// Strict ">" keeps equal elements in their original order (stable).
		for j >= 0 && out[j] > x {
			out[j+1] = out[j]
			j--
		}
		out[j+1] = x
	}
	return out
}

// MergeSort splits the input in half, sorts each half recursively and merges
// the two sorted halves.
//
// Complexity: O(n log n) time in every case; O(n) extra space for merging.
func MergeSort[T cmp.Ordered](xs []T) []T {
	if len(xs) <= 1 {
		return clone(xs)
	}
	mid := len(xs) / 2
	return merge(MergeSort(xs[:mid]), MergeSort(xs[mid:]))
}

// merge combines two sorted slices into one sorted slice.
func merge[T cmp.Ordered](left, right []T) []T {
	out := make([]T, 0, len(left)+len(right))
	i, j := 0, 0
	for i < len(left) && j < len(right) {
		// "<=" takes from the left on ties, which is what makes MergeSort stable.
		if left[i] <= right[j] {
			out = append(out, left[i])
			i++
		} else {
			out = append(out, right[j])
			j++
		}
	}
	out = append(out, left[i:]...)
	return append(out, right[j:]...)
}

// QuickSort partitions around a pivot and sorts the parts.
//
// Two design choices avoid the classic failure modes:
//   - The pivot is the median of the first, middle and last elements, so
//     sorted and reverse-sorted input split evenly instead of degrading to
//     O(n^2).
//   - Partitioning is three-way (less / equal / greater). Inputs with many
//     equal keys would otherwise degrade too.
//
// It recurses only into the SMALLER part and loops on the larger part. The
// smaller part has at most half the elements, so the recursion depth is at
// most log2(n) even in the worst case for time.
//
// Complexity: O(n log n) average time, O(n^2) worst; O(log n) stack depth.
func QuickSort[T cmp.Ordered](xs []T) []T {
	out := clone(xs)
	quickSort(out, 0, len(out)-1, 1)
	return out
}

// quickSort sorts a[lo..hi] (inclusive) in place. depth is the current
// recursion depth; the function returns the deepest level it reached so unit
// tests can check the O(log n) bound.
func quickSort[T cmp.Ordered](a []T, lo, hi, depth int) int {
	deepest := depth
	for lo < hi {
		lt, gt := partition3(a, lo, hi, medianOfThree(a, lo, hi))
		// a[lo..lt-1] < pivot, a[lt..gt] == pivot, a[gt+1..hi] > pivot.
		if lt-lo < hi-gt {
			deepest = max(deepest, quickSort(a, lo, lt-1, depth+1))
			lo = gt + 1 // loop on the larger right part
		} else {
			deepest = max(deepest, quickSort(a, gt+1, hi, depth+1))
			hi = lt - 1 // loop on the larger left part
		}
	}
	return deepest
}

// medianOfThree returns the median of a[lo], a[mid] and a[hi].
func medianOfThree[T cmp.Ordered](a []T, lo, hi int) T {
	x, y, z := a[lo], a[lo+(hi-lo)/2], a[hi]
	if x > y {
		x, y = y, x
	}
	if y > z {
		y = z
	}
	return max(x, y)
}

// partition3 is Dijkstra's "Dutch national flag" partition of a[lo..hi]
// around pivot. It returns lt and gt such that a[lo..lt-1] < pivot,
// a[lt..gt] == pivot and a[gt+1..hi] > pivot.
func partition3[T cmp.Ordered](a []T, lo, hi int, pivot T) (lt, gt int) {
	lt, i, gt := lo, lo, hi
	for i <= gt {
		switch {
		case a[i] < pivot:
			a[lt], a[i] = a[i], a[lt]
			lt++
			i++
		case a[i] > pivot:
			a[i], a[gt] = a[gt], a[i]
			gt-- // do not advance i: the swapped-in element is unexamined
		default:
			i++
		}
	}
	return lt, gt
}

// HeapSort builds a max-heap in the slice, then repeatedly swaps the maximum
// to the end and restores the heap on the shrinking prefix.
//
// Complexity: O(n log n) time in every case; O(1) extra space.
func HeapSort[T cmp.Ordered](xs []T) []T {
	out := clone(xs)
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

// CountingSort sorts integers by counting how many times each value occurs.
// It never compares two elements, which is how it beats the O(n log n)
// lower bound for comparison sorts.
//
// It is only practical when the value range k = max - min + 1 is small:
// memory grows with k, not with n.
//
// Complexity: O(n + k) time and space.
func CountingSort(xs []int) []int {
	out := make([]int, 0, len(xs))
	if len(xs) == 0 {
		return out
	}
	lo, hi := xs[0], xs[0]
	for _, x := range xs {
		lo, hi = min(lo, x), max(hi, x)
	}
	counts := make([]int, hi-lo+1) // offset by lo so negatives work
	for _, x := range xs {
		counts[x-lo]++
	}
	for offset, c := range counts {
		for ; c > 0; c-- {
			out = append(out, offset+lo)
		}
	}
	return out
}
