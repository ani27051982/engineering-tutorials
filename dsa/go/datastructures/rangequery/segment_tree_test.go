// Unit tests for segment_tree.go in the rangequery package.
//
// Author: Animesh Kumar Dubey

package rangequery

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// checkSegmentInvariants verifies every internal node against its children.
func checkSegmentInvariants(t *testing.T, st *SegmentTree) {
	t.Helper()
	var check func(k, lo, hi int)
	check = func(k, lo, hi int) {
		if lo == hi {
			if st.sums[k] != st.values[lo] || st.mins[k] != st.values[lo] {
				t.Fatalf("leaf %d holds %d/%d, value %d", lo, st.sums[k], st.mins[k], st.values[lo])
			}
			return
		}
		mid := (lo + hi) / 2
		check(2*k, lo, mid)
		check(2*k+1, mid+1, hi)
		if st.sums[k] != st.sums[2*k]+st.sums[2*k+1] || st.mins[k] != min(st.mins[2*k], st.mins[2*k+1]) {
			t.Fatalf("node %d [%d,%d] disagrees with its children", k, lo, hi)
		}
	}
	if len(st.values) > 0 {
		check(1, 0, len(st.values)-1)
	}
}

func TestSegmentTreeEmpty(t *testing.T) {
	st := NewSegmentTree(nil)
	if st.Size() != 0 || st.ToSlice() == nil {
		t.Fatal("empty tree state")
	}
	if _, err := st.RangeSum(0, 0); !errors.Is(err, ErrInvalidRange) {
		t.Errorf("RangeSum: %v", err)
	}
	if _, err := st.RangeMin(0, 0); !errors.Is(err, ErrInvalidRange) {
		t.Errorf("RangeMin: %v", err)
	}
	if err := st.Update(0, 1); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Update: %v", err)
	}
	if _, err := st.Get(0); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Get: %v", err)
	}
}

func TestSegmentTreeBadRanges(t *testing.T) {
	st := NewSegmentTree([]int{1, 2, 3})
	for _, r := range [][2]int{{-1, 1}, {2, 1}, {0, 3}, {3, 3}} {
		if _, err := st.RangeSum(r[0], r[1]); !errors.Is(err, ErrInvalidRange) {
			t.Errorf("RangeSum(%d, %d): %v", r[0], r[1], err)
		}
	}
	if err := st.Update(-1, 5); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Update(-1): %v", err)
	}
	if !slices.Equal(st.ToSlice(), []int{1, 2, 3}) {
		t.Fatal("a failed call changed the values")
	}
}

func TestSegmentTreeCopiesInput(t *testing.T) {
	input := []int{4, 5}
	st := NewSegmentTree(input)
	input[0] = 100
	if v, _ := st.Get(0); v != 4 {
		t.Fatal("the tree shares the caller's slice")
	}
	out := st.ToSlice()
	out[1] = 100
	if v, _ := st.Get(1); v != 5 {
		t.Fatal("ToSlice exposes the internal slice")
	}
}

// TestSegmentTreeAgainstBruteForce does seeded random assignments and
// checks every range against a direct loop.
func TestSegmentTreeAgainstBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(13))
	for _, n := range []int{1, 2, 5, 7, 11, 16, 33} {
		values := make([]int, n)
		for i := range values {
			values[i] = rng.Intn(41) - 20
		}
		st := NewSegmentTree(values)
		for step := 0; step < 50; step++ {
			i, v := rng.Intn(n), rng.Intn(41)-20
			_ = st.Update(i, v)
			values[i] = v
			checkSegmentInvariants(t, st)
			l := rng.Intn(n)
			r := l + rng.Intn(n-l)
			sum, low := 0, values[l]
			for _, x := range values[l : r+1] {
				sum += x
				low = min(low, x)
			}
			gotSum, _ := st.RangeSum(l, r)
			gotMin, _ := st.RangeMin(l, r)
			if gotSum != sum || gotMin != low {
				t.Fatalf("n=%d [%d,%d]: sum %d min %d, want %d %d", n, l, r, gotSum, gotMin, sum, low)
			}
		}
	}
}
