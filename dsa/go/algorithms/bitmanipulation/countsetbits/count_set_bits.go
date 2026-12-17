// Package countsetbits counts the 1 bits of an integer (its population
// count) with Brian Kernighan's trick.
//
// Author: Animesh Kumar Dubey
package countsetbits

import (
	"errors"
	"fmt"
)

// ErrOutOfRange is returned (wrapped) unless 0 <= n < 2^31.
var ErrOutOfRange = errors.New("n must be in [0, 2^31)")

// CountSetBits returns the number of 1 bits in n, for 0 <= n < 2^31 (the
// range every language of the tutorial handles the same way).
//
// n & (n - 1) clears the LOWEST set bit: subtracting 1 turns that bit to 0
// and every 0 below it to 1, and the AND removes those. So the loop runs once
// per set bit, not once per bit position. The range is checked first: with
// a negative n and an arithmetic right shift, the "shift until zero" version
// of this loop would never end. (The standard library's math/bits.OnesCount
// does the same job with a CPU instruction.)
//
// Complexity: O(number of set bits) time, O(1) space.
func CountSetBits(n int64) (int, error) {
	if n < 0 || n >= 1<<31 {
		return 0, fmt.Errorf("%w: %d", ErrOutOfRange, n)
	}
	count := 0
	for n != 0 {
		n &= n - 1 // drop the lowest set bit
		count++
	}
	return count, nil
}
