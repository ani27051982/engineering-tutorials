// Segment tree over a fixed-length int array answering range-sum and range-
// minimum queries with point assignment updates.
//
// Author: Animesh Kumar Dubey

package rangequery

import "slices"

// SegmentTree answers range-sum and range-minimum queries and supports point
// assignment over a fixed-length int array.
//
// Layout: node 1 covers [0, n-1]; node k covering [lo, hi] has children 2k
// (covering [lo, mid]) and 2k+1 (covering [mid+1, hi]), mid = (lo+hi)/2.
// Arrays of 4n nodes are always enough, whatever n (a power of two needs
// only 2n, other lengths can need more, which is why "2n" is a classic bug).
//
// Invariants: sums[k] and mins[k] are the sum and minimum of values over
// node k's range; values is the plain array.
type SegmentTree struct {
	values []int
	sums   []int
	mins   []int
}

// NewSegmentTree builds a tree over a copy of values (which may be empty).
//
// Complexity: O(n) time, O(4n) space.
func NewSegmentTree(values []int) *SegmentTree {
	n := len(values)
	t := &SegmentTree{
		values: slices.Clone(values),
		sums:   make([]int, 4*max(n, 1)),
		mins:   make([]int, 4*max(n, 1)),
	}
	if t.values == nil {
		t.values = []int{}
	}
	if n > 0 {
		t.build(1, 0, n-1)
	}
	return t
}

// pull recomputes node k from its two children.
func (t *SegmentTree) pull(k int) {
	t.sums[k] = t.sums[2*k] + t.sums[2*k+1]
	t.mins[k] = min(t.mins[2*k], t.mins[2*k+1])
}

func (t *SegmentTree) build(k, lo, hi int) {
	if lo == hi {
		t.sums[k], t.mins[k] = t.values[lo], t.values[lo]
		return
	}
	mid := (lo + hi) / 2
	t.build(2*k, lo, mid)
	t.build(2*k+1, mid+1, hi)
	t.pull(k)
}

func (t *SegmentTree) update(k, lo, hi, i, value int) {
	if lo == hi {
		t.sums[k], t.mins[k] = value, value
		return
	}
	mid := (lo + hi) / 2
	if i <= mid {
		t.update(2*k, lo, mid, i, value)
	} else {
		t.update(2*k+1, mid+1, hi, i, value)
	}
	t.pull(k)
}

// query returns the sum and minimum of [l, r] ∩ [lo, hi]; the caller
// guarantees the intersection is non-empty. A node fully inside [l, r]
// answers directly; at most two nodes per level are partially covered,
// hence O(log n).
func (t *SegmentTree) query(k, lo, hi, l, r int) (sum, minimum int) {
	if l <= lo && hi <= r {
		return t.sums[k], t.mins[k]
	}
	mid := (lo + hi) / 2
	if r <= mid {
		return t.query(2*k, lo, mid, l, r)
	}
	if l > mid {
		return t.query(2*k+1, mid+1, hi, l, r)
	}
	s1, m1 := t.query(2*k, lo, mid, l, r)
	s2, m2 := t.query(2*k+1, mid+1, hi, l, r)
	return s1 + s2, min(m1, m2)
}

// Update ASSIGNS a[i] = value (it does not add to it) and fixes the sums and
// minima on the path from the leaf to the root. ErrIndexOutOfRange for a
// bad i.
//
// Complexity: O(log n).
func (t *SegmentTree) Update(i, value int) error {
	if err := checkIndex(i, len(t.values)); err != nil {
		return err
	}
	t.values[i] = value
	t.update(1, 0, len(t.values)-1, i, value)
	return nil
}

// RangeSum returns a[l] + ... + a[r] (inclusive), or ErrInvalidRange.
//
// Complexity: O(log n).
func (t *SegmentTree) RangeSum(l, r int) (int, error) {
	if err := checkRange(l, r, len(t.values)); err != nil {
		return 0, err
	}
	s, _ := t.query(1, 0, len(t.values)-1, l, r)
	return s, nil
}

// RangeMin returns min(a[l..r]) (inclusive), or ErrInvalidRange.
//
// Complexity: O(log n).
func (t *SegmentTree) RangeMin(l, r int) (int, error) {
	if err := checkRange(l, r, len(t.values)); err != nil {
		return 0, err
	}
	_, m := t.query(1, 0, len(t.values)-1, l, r)
	return m, nil
}

// Get returns a[i], or ErrIndexOutOfRange.
//
// Complexity: O(1) (from the kept copy of the values).
func (t *SegmentTree) Get(i int) (int, error) {
	if err := checkIndex(i, len(t.values)); err != nil {
		return 0, err
	}
	return t.values[i], nil
}

// Size returns n.
//
// Complexity: O(1).
func (t *SegmentTree) Size() int { return len(t.values) }

// ToSlice returns a copy of the current values (never nil).
//
// Complexity: O(n).
func (t *SegmentTree) ToSlice() []int { return append([]int{}, t.values...) }
