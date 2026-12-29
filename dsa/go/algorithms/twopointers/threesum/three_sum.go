// Package threesum finds every distinct triplet of values that adds up to a
// target, with a sort followed by two pointers.
//
// Author: Animesh Kumar Dubey
package threesum

import "slices"

// ThreeSum returns all DISTINCT value triplets [a, b, c] taken from three
// different positions of nums with a + b + c == target. Each triplet is
// sorted (a <= b <= c) and the list is sorted lexicographically, with no
// duplicates. Fewer than three numbers give an empty, non-nil slice. nums is
// not modified.
//
// Sort a copy. For each i (skipping a value equal to the previous one, which
// would only repeat triplets), look for pairs in a[i+1:] summing to
// target - a[i] with two pointers lo and hi: a sum that is too small can only
// grow by moving lo right, a sum that is too large only shrink by moving hi
// left. After a hit, move lo past every copy of its value so the same pair
// is not reported again, and step hi in. Because i, lo and hi only increase
// in value order, the output comes out already sorted.
//
// Sums are kept in int (64-bit), so they wrap around for numbers near its limits.
//
// Complexity: O(n^2) time (O(n log n) sort + n two-pointer passes), O(n)
// space for the copy.
func ThreeSum(nums []int, target int) [][]int {
	a := slices.Clone(nums)
	slices.Sort(a)
	out := [][]int{}
	for i := 0; i+2 < len(a); i++ {
		if i > 0 && a[i] == a[i-1] {
			continue // same first value => same triplets as before
		}
		lo, hi := i+1, len(a)-1
		for lo < hi {
			switch sum := a[i] + a[lo] + a[hi]; {
			case sum < target:
				lo++
			case sum > target:
				hi--
			default:
				out = append(out, []int{a[i], a[lo], a[hi]})
				lo++
				for lo < hi && a[lo] == a[lo-1] {
					lo++
				}
				hi--
			}
		}
	}
	return out
}
