// Package linearsearch implements linear (sequential) search.
//
// Author: Animesh Kumar Dubey
package linearsearch

// LinearSearch returns the index of the first element equal to target, or -1.
// It works on unsorted input and on any comparable type.
//
// Complexity: O(n) time, O(1) space.
func LinearSearch[T comparable](xs []T, target T) int {
	for i, x := range xs {
		if x == target {
			return i
		}
	}
	return -1
}
