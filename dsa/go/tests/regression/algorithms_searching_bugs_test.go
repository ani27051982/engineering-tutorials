//go:build regression

// Regression tests: algorithms searching bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"fmt"
	"math"
	"testing"
	"time"

	"tutorials/dsa/algorithms/searching/binarysearchonanswer"
	"tutorials/dsa/algorithms/searching/exponentialsearch"
	"tutorials/dsa/algorithms/searching/interpolationsearch"
	"tutorials/dsa/algorithms/searching/jumpsearch"
)

// Named bug tests for the searching lessons added by the CORE part.

// When xs[lo] == xs[hi] the interpolation formula divides by zero.
func TestCoreInterpolationSearchAllEqualDoesNotDivideByZero(t *testing.T) {
	xs := []int{7, 7, 7, 7, 7}
	if got := interpolationsearch.InterpolationSearch(xs, 7); got != 0 {
		t.Errorf("hit = %d, want 0 (leftmost)", got)
	}
	for _, target := range []int{6, 8} {
		if got := interpolationsearch.InterpolationSearch(xs, target); got != -1 {
			t.Errorf("miss %d = %d, want -1", target, got)
		}
	}
}

// Computing (target - xs[lo]) * (hi - lo) in int wraps for values that are far
// apart: the probe leaves the range (a panic) or the search never ends.
func TestCoreInterpolationSearchWideValuesDoNotOverflow(t *testing.T) {
	xs := []int{0, 1e18, 2e18, 3e18, 4e18, 5e18, 6e18, 7e18, 8e18, 9e18}
	withDeadline(t, 5*time.Second, func() string {
		for i, x := range xs {
			if got := interpolationsearch.InterpolationSearch(xs, x); got != i {
				return fmt.Sprintf("InterpolationSearch(%d) = %d, want %d", x, got, i)
			}
		}
		return ""
	})
}

// Jumping while the FIRST element of the next block is < target, and
// returning the first match, finds a non-leftmost copy when duplicates
// straddle a block boundary.
func TestCoreJumpSearchReturnsLeftmostDuplicate(t *testing.T) {
	xs := []int{1, 2, 3, 5, 5, 5, 5, 5, 5, 9} // step 3: blocks [0,3) [3,6) [6,9) [9,10)
	if got := jumpsearch.JumpSearch(xs, 5); got != 3 {
		t.Fatalf("JumpSearch = %d, want 3", got)
	}
	long := []int{0, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4}
	if got := jumpsearch.JumpSearch(long, 4); got != 1 {
		t.Fatalf("JumpSearch(long block) = %d, want 1", got)
	}
}

// Off-by-one range bounds in the second phase miss index 0 or the element
// exactly at the final bound (the last of 17).
func TestCoreExponentialSearchFindsFirstAndLast(t *testing.T) {
	xs := make([]int, 17)
	for i := range xs {
		xs[i] = 3 * i
	}
	if got := exponentialsearch.ExponentialSearch(xs, 0); got != 0 {
		t.Errorf("first = %d, want 0", got)
	}
	if got := exponentialsearch.ExponentialSearch(xs, 48); got != 16 {
		t.Errorf("last = %d, want 16", got)
	}
}

// mid*mid overflows int64 for large n unless the range is capped.
func TestCoreIntegerSqrtMidSquaredDoesNotOverflow(t *testing.T) {
	for n, want := range map[int]int{1<<53 - 1: 94906265, math.MaxInt64: 3037000499} {
		if got, err := binarysearchonanswer.IntSqrt(n); err != nil || got != want {
			t.Errorf("IntSqrt(%d) = %d, %v; want %d", n, got, err, want)
		}
	}
}

// Starting the capacity search at 1 instead of the heaviest package returns
// a capacity that cannot carry that package.
func TestCoreShipCapacityNeverBelowHeaviestPackage(t *testing.T) {
	cases := []struct {
		weights   []int
		days, max int
	}{{[]int{10}, 1, 10}, {[]int{5, 5, 5}, 3, 5}, {[]int{1, 9, 1}, 3, 9}}
	for _, c := range cases {
		if got, err := binarysearchonanswer.ShipWithinDays(c.weights, c.days); err != nil || got != c.max {
			t.Errorf("ShipWithinDays(%v, %d) = %d, %v; want %d", c.weights, c.days, got, err, c.max)
		}
	}
}

// Computing ceil(p / k) in floating point, or as (p + k - 1) / k without
// care, goes wrong for huge piles.
func TestCoreKokoHoursHugePileExactCeil(t *testing.T) {
	if got, err := binarysearchonanswer.MinEatingSpeed([]int{1_000_000_000}, 2); err != nil || got != 500_000_000 {
		t.Errorf("huge pile: %d, %v", got, err)
	}
	huge := math.MaxInt64 - 1 // (p + k - 1) would overflow for k near p
	if got, err := binarysearchonanswer.MinEatingSpeed([]int{huge}, 1); err != nil || got != huge {
		t.Errorf("max pile, one hour: %d, %v; want %d", got, err, huge)
	}
	if _, err := binarysearchonanswer.MinEatingSpeed([]int{3, 3}, 1); !errors.Is(err, binarysearchonanswer.ErrNotEnoughHours) {
		t.Errorf("impossible: %v", err)
	}
}
