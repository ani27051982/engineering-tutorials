// Package rangequery implements two trees for range queries over an integer
// array with point updates:
//
//   - SegmentTree (segment_tree.go): range sum AND range minimum, point
//     assignment, all O(log n).
//   - FenwickTree (fenwick_tree.go), a.k.a. binary indexed tree: prefix and
//     range sums with point add/assign in O(log n), in a single array of
//     n+1 ints.
//
// A plain array answers a range sum in O(n); a prefix-sum array answers it
// in O(1) but needs O(n) per update. These trees balance both at O(log n).
//
// Ranges are INCLUSIVE [l, r] and 0-based; a range with l > r, l < 0 or
// r >= n is an error (so every range query on an empty tree fails).
//
// Author: Animesh Kumar Dubey
package rangequery

import (
	"errors"
	"fmt"
)

// Errors returned for bad indices and ranges. Wrapped with details, so
// compare with errors.Is.
var (
	ErrIndexOutOfRange = errors.New("index out of range")
	ErrInvalidRange    = errors.New("invalid range")
)

func checkIndex(i, n int) error {
	if i < 0 || i >= n {
		return fmt.Errorf("%w: %d, valid range [0, %d)", ErrIndexOutOfRange, i, n)
	}
	return nil
}

func checkRange(l, r, n int) error {
	if l < 0 || l > r || r >= n {
		return fmt.Errorf("%w: [%d, %d] on %d elements", ErrInvalidRange, l, r, n)
	}
	return nil
}
