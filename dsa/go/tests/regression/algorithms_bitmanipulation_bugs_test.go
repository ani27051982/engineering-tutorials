//go:build regression

// Regression tests: algorithms bitmanipulation bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"
	"time"

	"tutorials/dsa/algorithms/bitmanipulation/bitmasksubsets"
	"tutorials/dsa/algorithms/bitmanipulation/countsetbits"
	"tutorials/dsa/algorithms/bitmanipulation/poweroftwo"
	"tutorials/dsa/algorithms/bitmanipulation/singlenumber"
)

// Named bug regressions for the bit-manipulation lessons.

// Bug: a shift-until-zero loop never ends on a negative number (arithmetic
// shift keeps the sign bit). The range check must come first.
func TestMoreCountSetBitsRejectsNegativeInsteadOfLooping(t *testing.T) {
	withDeadline(t, 2*time.Second, func() string {
		if _, err := countsetbits.CountSetBits(-1); err == nil {
			return "CountSetBits(-1) must be an error"
		}
		return ""
	})
}

// Bug: n & (n-1) == 0 alone says 0 (and -2^31) is a power of two.
func TestMorePowerOfTwoRejectsZeroAndNegatives(t *testing.T) {
	for _, n := range []int64{0, -(1 << 31), -2} {
		if poweroftwo.IsPowerOfTwo(n) {
			t.Errorf("IsPowerOfTwo(%d) = true", n)
		}
	}
}

// Bug: starting the accumulator at nums[0] and XOR-ing nums[0] again.
func TestMoreSingleNumberStartsTheAccumulatorAtZero(t *testing.T) {
	if got, err := singlenumber.SingleNumber([]int{5, 3, 3}); err != nil || got != 5 {
		t.Errorf("got %d, %v; want 5", got, err)
	}
}

// Bugs: reading bit n-1-i reverses the elements; mask < 2^n - 1 drops the
// full set.
func TestMoreBitmaskSubsetsBitOrderAndFullSet(t *testing.T) {
	got, err := bitmasksubsets.BitmaskSubsets([]int{1, 2})
	assertJSONEqual(t, "BitmaskSubsets", got, [][]int{{}, {1}, {2}, {1, 2}})
	if err != nil {
		t.Error(err)
	}
}
