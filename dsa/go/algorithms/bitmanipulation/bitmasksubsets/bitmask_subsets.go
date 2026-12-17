// Package bitmasksubsets lists every subset of a slice by counting through
// bit masks: bit i of the mask says whether items[i] is in the subset.
//
// Author: Animesh Kumar Dubey
package bitmasksubsets

import (
	"errors"
	"fmt"
)

// MaxItems is the largest input accepted: 2^20 subsets is already about a
// million slices.
const MaxItems = 20

// ErrTooManyItems is returned (wrapped) for more than MaxItems items, before
// anything is generated.
var ErrTooManyItems = errors.New("too many items")

// BitmaskSubsets returns all 2^n subsets of items in MASK order: for mask =
// 0, 1, ..., 2^n - 1 the subset holds items[i] for every set bit i, listed in
// index order. [1, 2, 3] gives [] [1] [2] [1 2] [3] [1 3] [2 3] [1 2 3].
// Duplicates are not merged; [] gives [[]].
//
// Counting from 0 to 2^n - 1 visits every combination of n bits exactly
// once, so no recursion is needed. Bit i (mask>>i & 1) maps to items[i],
// not items[n-1-i], so mask 1 is the first item.
//
// Complexity: O(n * 2^n) time, O(n * 2^n) space for the output.
func BitmaskSubsets(items []int) ([][]int, error) {
	n := len(items)
	if n > MaxItems {
		return nil, fmt.Errorf("%w: %d > %d", ErrTooManyItems, n, MaxItems)
	}
	out := make([][]int, 0, 1<<n)
	for mask := 0; mask < 1<<n; mask++ { // < 2^n, i.e. up to and including the full set
		subset := []int{}
		for i := 0; i < n; i++ {
			if mask>>i&1 == 1 {
				subset = append(subset, items[i])
			}
		}
		out = append(out, subset)
	}
	return out, nil
}
