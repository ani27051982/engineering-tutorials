// Package countingsort implements counting sort for integers.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package countingsort

// CountingSort sorts integers by counting how many times each value occurs.
// It never compares two elements, which is how it beats the O(n log n)
// lower bound for comparison sorts.
//
// It is only practical when the value range k = max - min + 1 is small:
// memory grows with k, not with n. Negative values work because counts are
// offset by the minimum.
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
	counts := make([]int, hi-lo+1) // counts[v-lo] = occurrences of v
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
