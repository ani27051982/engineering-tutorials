//go:build regression

// Regression tests: algorithms twopointers threesum bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/twopointers/threesum"
)

// Named bug regressions for three sum.

// Bug: not skipping repeated values reports the same triplet many times.
func TestMoreThreeSumReportsEachTripletOnce(t *testing.T) {
	got := threesum.ThreeSum([]int{0, 0, 0, 0, 0, 0, -1, 1, -1, 1}, 0)
	assertJSONEqual(t, "ThreeSum", got, [][]int{{-1, 0, 1}, {0, 0, 0}})
}

// Bug: the classic LeetCode version hard-codes target 0.
func TestMoreThreeSumHonoursANonZeroTarget(t *testing.T) {
	got := threesum.ThreeSum([]int{1, 2, 3, 4, 5}, 9)
	assertJSONEqual(t, "ThreeSum", got, [][]int{{1, 3, 5}, {2, 3, 4}})
}
