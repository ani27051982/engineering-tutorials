// Package pairsum finds two numbers in a sorted slice that add up to a
// target, with two pointers moving towards each other.
//
// Author: Animesh Kumar Dubey
package pairsum

// PairSum finds two positions i < j in an ascending slice with
// sorted[i] + sorted[j] == target and returns [i, j], or an empty (non-nil)
// slice.
//
// Why it is correct: if the sum is too small, sorted[i] cannot pair with
// anything at or left of j (they are all <= sorted[j]), so i can move right.
// Symmetrically, a sum that is too large rules out sorted[j].
//
// Sums are kept in int (64-bit), so they wrap around for numbers near its limits.
//
// Complexity: O(n) time, O(1) space.
func PairSum(sorted []int, target int) []int {
	i, j := 0, len(sorted)-1
	for i < j { // strict: an element must not pair with itself
		sum := sorted[i] + sorted[j]
		switch {
		case sum == target:
			return []int{i, j}
		case sum < target:
			i++
		default:
			j--
		}
	}
	return []int{}
}
