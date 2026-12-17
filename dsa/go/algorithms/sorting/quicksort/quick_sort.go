// Package quicksort implements quick sort with a median-of-three pivot,
// three-way partitioning and recursion on the smaller side only.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package quicksort

import "cmp"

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
// Complexity: O(n log n) average time, O(n^2) worst (very unlikely);
// O(log n) stack depth. Not stable.
func QuickSort[T cmp.Ordered](xs []T) []T {
	out := make([]T, len(xs)) // never nil, so callers can compare with []T{}
	copy(out, xs)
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
