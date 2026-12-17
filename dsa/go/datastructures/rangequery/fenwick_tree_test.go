// Unit tests for fenwick_tree.go in the rangequery package.
//
// Author: Animesh Kumar Dubey

package rangequery

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// checkFenwickInvariants verifies tree[i] == sum of a[i-lowbit(i)+1 .. i].
func checkFenwickInvariants(t *testing.T, f *FenwickTree) {
	t.Helper()
	for i := 1; i < len(f.tree); i++ {
		sum := 0
		for _, v := range f.values[i-lowbit(i) : i] {
			sum += v
		}
		if f.tree[i] != sum {
			t.Fatalf("tree[%d] = %d, want %d", i, f.tree[i], sum)
		}
	}
}

func TestLowbit(t *testing.T) {
	for _, c := range [][2]int{{1, 1}, {6, 2}, {12, 4}, {16, 16}, {7, 1}} {
		if got := lowbit(c[0]); got != c[1] {
			t.Errorf("lowbit(%d) = %d, want %d", c[0], got, c[1])
		}
	}
}

func TestFenwickEmptyAndErrors(t *testing.T) {
	f := NewFenwickTree([]int{})
	if f.Size() != 0 || f.ToSlice() == nil {
		t.Fatal("empty tree state")
	}
	if _, err := f.PrefixSum(0); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("PrefixSum: %v", err)
	}
	if _, err := f.RangeSum(0, 0); !errors.Is(err, ErrInvalidRange) {
		t.Errorf("RangeSum: %v", err)
	}
	g := NewFenwickTree([]int{1, 2})
	for name, err := range map[string]error{
		"Add(2)": g.Add(2, 1), "Update(-1)": g.Update(-1, 1),
	} {
		if !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("%s: %v", name, err)
		}
	}
	if _, err := g.Get(2); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Get(2): %v", err)
	}
	if !slices.Equal(g.ToSlice(), []int{1, 2}) {
		t.Fatal("a failed call changed the values")
	}
}

func TestFenwickBuildIsLinearButEqualToRepeatedAdd(t *testing.T) {
	values := []int{3, -1, 4, 1, -5, 9, 2, 6, 5, 3, 5}
	built := NewFenwickTree(values)
	added := NewFenwickTree(make([]int, len(values)))
	for i, v := range values {
		_ = added.Add(i, v)
	}
	checkFenwickInvariants(t, built)
	if !slices.Equal(built.tree, added.tree) {
		t.Fatalf("O(n) build %v differs from repeated Add %v", built.tree, added.tree)
	}
}

// TestFenwickAgainstBruteForce does seeded random adds and assignments.
func TestFenwickAgainstBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(14))
	for _, n := range []int{1, 3, 7, 8, 11, 32} {
		values := make([]int, n)
		f := NewFenwickTree(values)
		for step := 0; step < 60; step++ {
			i, v := rng.Intn(n), rng.Intn(21)-10
			if rng.Intn(2) == 0 {
				_ = f.Add(i, v)
				values[i] += v
			} else {
				_ = f.Update(i, v)
				values[i] = v
			}
			checkFenwickInvariants(t, f)
			l := rng.Intn(n)
			r := l + rng.Intn(n-l)
			sum, prefix := 0, 0
			for k := 0; k <= r; k++ {
				prefix += values[k]
				if k >= l {
					sum += values[k]
				}
			}
			gotRange, _ := f.RangeSum(l, r)
			gotPrefix, _ := f.PrefixSum(r)
			if gotRange != sum || gotPrefix != prefix {
				t.Fatalf("n=%d [%d,%d]: range %d prefix %d, want %d %d", n, l, r, gotRange, gotPrefix, sum, prefix)
			}
		}
	}
}
