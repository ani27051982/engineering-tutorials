//go:build regression

// Regression tests: algorithms divideandconquer bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"
	"time"

	"tutorials/dsa/algorithms/divideandconquer/closestpair"
	"tutorials/dsa/algorithms/divideandconquer/mergesort"
	"tutorials/dsa/algorithms/divideandconquer/quickselect"
	"tutorials/dsa/algorithms/divideandconquer/strassen"
)

// Named bug regressions for the divide-and-conquer lessons.

// Bug: < instead of <= in the merge counts equal pairs as inversions.
func TestMoreInversionsDoNotCountEqualValues(t *testing.T) {
	if got := mergesort.MergeSortCountInversions([]int{2, 2, 2, 2}); got.Inversions != 0 {
		t.Errorf("inversions = %d, want 0", got.Inversions)
	}
}

// Bug: adding 1 instead of len(left) - i when a right value jumps ahead.
func TestMoreInversionsCountEveryRemainingLeftValue(t *testing.T) {
	if got := mergesort.MergeSortCountInversions([]int{5, 4, 3, 2, 1}); got.Inversions != 10 {
		t.Errorf("inversions = %d, want 10", got.Inversions)
	}
}

// Bug: treating k as 0-based.
func TestMoreQuickselectKIsOneBased(t *testing.T) {
	if got, err := quickselect.Quickselect([]int{3, 1, 2}, 1); err != nil || got != 1 {
		t.Errorf("Quickselect(k=1) = %d, %v; want the minimum 1", got, err)
	}
	if _, err := quickselect.Quickselect([]int{3, 1, 2}, 0); err == nil {
		t.Error("k=0 must be an error")
	}
}

// Bug: a partition that does not make progress on equal keys loops forever.
func TestMoreQuickselectTerminatesOnAllEqualInput(t *testing.T) {
	in := make([]int, 5000)
	withDeadline(t, 5*time.Second, func() string {
		if got, err := quickselect.Quickselect(in, 2500); err != nil || got != 0 {
			return "Quickselect on all-equal input returned the wrong value"
		}
		return ""
	})
}

// Bug: ignoring pairs that straddle the split line.
func TestMoreClosestPairChecksPairsAcrossTheSplit(t *testing.T) {
	got, err := closestpair.ClosestPair([]closestpair.Point{{0, 0}, {10, 0}, {20, 0}, {21, 0}, {31, 0}, {41, 0}})
	if err != nil || got != 1 {
		t.Errorf("got %d, %v; want 1", got, err)
	}
}

// Bug: returning the padded power-of-two result instead of rows(a) x cols(b).
func TestMoreStrassenStripsThePadding(t *testing.T) {
	got, err := strassen.Strassen([][]int{{1, 2, 3}, {4, 5, 6}, {7, 8, 9}}, [][]int{{1, 0, 0}, {0, 1, 0}, {0, 0, 1}})
	assertJSONEqual(t, "Strassen", got, [][]int{{1, 2, 3}, {4, 5, 6}, {7, 8, 9}})
	if err != nil {
		t.Error(err)
	}
}

// Bug: a sign error in C22 = M1 - M2 + M3 + M6 only shows in the bottom-right.
func TestMoreStrassenBottomRightQuadrantSigns(t *testing.T) {
	got, err := strassen.Strassen([][]int{{1, 2}, {3, 4}}, [][]int{{5, 6}, {7, 8}})
	if err != nil || got[1][1] != 50 {
		t.Errorf("got %v, %v; want C22 = 50", got, err)
	}
}
