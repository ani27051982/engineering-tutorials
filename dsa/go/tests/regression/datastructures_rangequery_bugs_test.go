//go:build regression

// Regression tests: datastructures rangequery bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/rangequery"
)

// Named bug regressions for the segment tree and the Fenwick tree.

// Bug (segment_tree_update_is_assignment_not_increment): Update added the
// value instead of assigning it, which only shows on the second update of
// the same index.
func TestDSSegmentTreeUpdateIsAssignmentNotIncrement(t *testing.T) {
	for name, tree := range map[string]interface {
		Update(i, v int) error
		RangeSum(l, r int) (int, error)
	}{"segment": rangequery.NewSegmentTree([]int{1, 2, 3}), "fenwick": rangequery.NewFenwickTree([]int{1, 2, 3})} {
		tree.Update(1, 10)
		tree.Update(1, 10)
		if s, _ := tree.RangeSum(0, 2); s != 14 {
			t.Fatalf("%s: RangeSum after Update(1, 10) twice = %d, want 14", name, s)
		}
	}
}

// Bug (fenwick_update_delta_needs_64_bits): Update computed value - a[i] in
// 32 bits; the change from -2e9 to 2e9 wrapped and broke every later sum.
func TestDSFenwickUpdateDeltaNeeds64Bits(t *testing.T) {
	f := rangequery.NewFenwickTree([]int{-2_000_000_000, 1})
	f.Update(0, 2_000_000_000)
	if s, err := f.RangeSum(0, 1); err != nil || s != 2_000_000_001 {
		t.Fatalf("RangeSum(0, 1) = %d, %v; want 2000000001", s, err)
	}
}

// Bug (fenwick_prefix_sum_is_inclusive): PrefixSum(i) returned the sum of
// the first i values, dropping a[i].
func TestDSFenwickPrefixSumIsInclusive(t *testing.T) {
	f := rangequery.NewFenwickTree([]int{5, 1, 2})
	for i, want := range []int{5, 6, 8} {
		if got, _ := f.PrefixSum(i); got != want {
			t.Fatalf("PrefixSum(%d) = %d, want %d", i, got, want)
		}
	}
}

// Bug (range_query_non_power_of_two_length): a segment tree sized 2n, or a
// Fenwick loop bound off by one, breaks for lengths like 7 and 11.
func TestDSRangeQueryNonPowerOfTwoLength(t *testing.T) {
	for _, n := range []int{7, 11} {
		values := make([]int, n)
		for i := range values {
			values[i] = (i*7)%5 - 2
		}
		st := rangequery.NewSegmentTree(values)
		ft := rangequery.NewFenwickTree(values)
		for l := 0; l < n; l++ {
			sum, low := 0, values[l]
			for r := l; r < n; r++ {
				sum += values[r]
				low = min(low, values[r])
				s1, _ := st.RangeSum(l, r)
				m1, _ := st.RangeMin(l, r)
				s2, _ := ft.RangeSum(l, r)
				if s1 != sum || s2 != sum || m1 != low {
					t.Fatalf("n=%d [%d,%d]: segment sum %d min %d, fenwick sum %d; want %d and %d", n, l, r, s1, m1, s2, sum, low)
				}
			}
		}
	}
}
