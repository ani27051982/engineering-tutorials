// Package quickselect finds the k-th smallest value of a slice in expected
// linear time by partitioning like quicksort but recursing into one side
// only.
//
// Author: Animesh Kumar Dubey
package quickselect

import (
	"errors"
	"fmt"
)

// ErrKOutOfRange is returned (wrapped) unless 1 <= k <= len(items).
var ErrKOutOfRange = errors.New("k must be between 1 and len(items)")

// Quickselect returns the k-th smallest value of items, with k 1-BASED: k =
// 1 is the minimum and k = len(items) the maximum. Duplicates count
// separately, so the answer always equals sorted(items)[k-1]. Works on a
// copy; items is not modified.
//
// Each round runs a Lomuto partition around the LAST element of the current
// range [lo, hi]: values smaller than the pivot move to the front, then the
// pivot lands at its final sorted position `store`. If that is the target
// index k-1 we are done; otherwise only the side containing the target
// survives, so the loop never revisits the other side (iterative, no
// recursion).
//
// Pivot rule: last element. That is simple and deterministic but O(n^2) on
// sorted input or many equal values; a random pivot gives O(n) expected time
// on every input, and median-of-medians guarantees O(n) worst case.
//
// Complexity: O(n) average, O(n^2) worst case time; O(n) space for the copy.
func Quickselect(items []int, k int) (int, error) {
	if k < 1 || k > len(items) {
		return 0, fmt.Errorf("%w: k = %d, len = %d", ErrKOutOfRange, k, len(items))
	}
	a := append([]int{}, items...)
	lo, hi, target := 0, len(a)-1, k-1
	for {
		pivot, store := a[hi], lo
		for i := lo; i < hi; i++ {
			if a[i] < pivot {
				a[i], a[store] = a[store], a[i]
				store++
			}
		}
		a[store], a[hi] = a[hi], a[store] // pivot is now in its sorted position
		switch {
		case store == target:
			return a[store], nil
		case store < target:
			lo = store + 1
		default:
			hi = store - 1
		}
	}
}
