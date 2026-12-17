// Fenwick tree (binary indexed tree) giving point updates and prefix and range
// sums in logarithmic time, built in linear time.
//
// Author: Animesh Kumar Dubey

package rangequery

import "slices"

// lowbit returns the lowest set bit of i (i & -i in two's complement):
// lowbit(12) = lowbit(0b1100) = 4.
func lowbit(i int) int { return i & -i }

// FenwickTree (binary indexed tree) answers prefix and range sums with point
// updates. It is 1-based internally: tree[i] holds the sum of the
// lowbit(i) values ending at position i, a[i-lowbit(i)+1 .. i] (1-based).
//
//   - prefix(i) adds tree[i], then jumps to i - lowbit(i), until 0;
//   - add(i, d) adds d to tree[i], then jumps to i + lowbit(i), until > n.
//
// Each jump clears or carries one bit, so both take O(log n) steps.
//
// A copy of the plain values is kept, so Get is O(1) and Update (an
// assignment) can be written as Add(i, value - a[i]).
type FenwickTree struct {
	values []int
	tree   []int // tree[0] is unused
}

// NewFenwickTree builds a tree over a copy of values (which may be empty).
// It starts from tree = [0, a...] and pushes each partial sum once to its
// parent i + lowbit(i), which is O(n) instead of n calls to Add.
//
// Complexity: O(n).
func NewFenwickTree(values []int) *FenwickTree {
	n := len(values)
	t := &FenwickTree{values: slices.Clone(values), tree: make([]int, n+1)}
	if t.values == nil {
		t.values = []int{}
	}
	copy(t.tree[1:], values)
	for i := 1; i <= n; i++ {
		if j := i + lowbit(i); j <= n {
			t.tree[j] += t.tree[i]
		}
	}
	return t
}

// prefix returns a[0] + ... + a[count-1]: the sum of the first count values.
func (t *FenwickTree) prefix(count int) int {
	total := 0
	for i := count; i > 0; i -= lowbit(i) {
		total += t.tree[i]
	}
	return total
}

// Add performs a[i] += delta (i is 0-based), or returns ErrIndexOutOfRange.
//
// Complexity: O(log n).
func (t *FenwickTree) Add(i, delta int) error {
	if err := checkIndex(i, len(t.values)); err != nil {
		return err
	}
	t.values[i] += delta
	for j := i + 1; j < len(t.tree); j += lowbit(j) {
		t.tree[j] += delta
	}
	return nil
}

// Update ASSIGNS a[i] = value, done as Add(i, value - a[i]).
// ErrIndexOutOfRange for a bad i.
//
// Complexity: O(log n).
func (t *FenwickTree) Update(i, value int) error {
	if err := checkIndex(i, len(t.values)); err != nil {
		return err
	}
	return t.Add(i, value-t.values[i])
}

// PrefixSum returns a[0] + ... + a[i], INCLUSIVE of a[i], or
// ErrIndexOutOfRange for i < 0 or i >= n. Inclusive means prefix(i + 1) in
// the 1-based internals; prefix(i) would silently drop a[i].
//
// Complexity: O(log n).
func (t *FenwickTree) PrefixSum(i int) (int, error) {
	if err := checkIndex(i, len(t.values)); err != nil {
		return 0, err
	}
	return t.prefix(i + 1), nil
}

// RangeSum returns a[l] + ... + a[r] (inclusive) as the difference of two
// prefix sums, or ErrInvalidRange.
//
// Complexity: O(log n).
func (t *FenwickTree) RangeSum(l, r int) (int, error) {
	if err := checkRange(l, r, len(t.values)); err != nil {
		return 0, err
	}
	return t.prefix(r+1) - t.prefix(l), nil
}

// Get returns a[i], or ErrIndexOutOfRange.
//
// Complexity: O(1).
func (t *FenwickTree) Get(i int) (int, error) {
	if err := checkIndex(i, len(t.values)); err != nil {
		return 0, err
	}
	return t.values[i], nil
}

// Size returns n.
//
// Complexity: O(1).
func (t *FenwickTree) Size() int { return len(t.values) }

// ToSlice returns a copy of the current values (never nil).
//
// Complexity: O(n).
func (t *FenwickTree) ToSlice() []int { return append([]int{}, t.values...) }
