// Package singlenumber finds the one value that appears once when every
// other value appears exactly twice, using XOR.
//
// Author: Animesh Kumar Dubey
package singlenumber

import "errors"

// ErrEmpty is returned for an empty slice.
var ErrEmpty = errors.New("nums must not be empty")

// SingleNumber returns the XOR of all values. When every value appears
// exactly twice except one, that is the lonely value: XOR is commutative and
// associative, x ^ x = 0 and x ^ 0 = x, so the pairs cancel whatever their
// order. Negative numbers work too (their two's-complement bits cancel the
// same way). The precondition is NOT checked; on other inputs the result is
// just the XOR of everything.
//
// The accumulator starts at 0, the identity of XOR; starting at nums[0] and
// then XOR-ing nums[0] again would cancel it.
//
// Complexity: O(n) time, O(1) extra space (a hash set would need O(n)).
func SingleNumber(nums []int) (int, error) {
	if len(nums) == 0 {
		return 0, ErrEmpty
	}
	acc := 0
	for _, x := range nums {
		acc ^= x
	}
	return acc, nil
}
