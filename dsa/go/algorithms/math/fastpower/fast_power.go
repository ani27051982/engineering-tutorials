// Package fastpower computes base^exp mod m by repeated squaring.
//
// Author: Animesh Kumar Dubey
package fastpower

import (
	"errors"
	"fmt"
)

// MaxModulus is the largest modulus accepted. It keeps (mod-1)^2 below 2^53
// so the R and JavaScript versions of this lesson, which use float64, stay
// exact; Go's int64 could go further, but every language shares the limit.
const MaxModulus = 94_906_265

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrNegativeExponent is returned for exp < 0.
	ErrNegativeExponent = errors.New("exponent must be non-negative")
	// ErrModulusOutOfRange is returned unless 1 <= mod <= MaxModulus.
	ErrModulusOutOfRange = errors.New("modulus must be between 1 and MaxModulus")
)

// FastPower returns base^exp mod mod, in [0, mod).
//
// Square-and-multiply: read exp in binary from the lowest bit. b holds
// base^(2^i) mod mod; whenever bit i of exp is 1, multiply it into the
// result. exp = 13 = 1101b gives base^8 * base^4 * base^1. Reducing after
// every multiplication keeps numbers below mod^2.
//
// A negative base is first moved into [0, mod) with ((base % mod) + mod) %
// mod, because Go's % keeps the sign. exp = 0 gives 1 % mod, so 0^0 = 1 and
// anything mod 1 is 0.
//
// Complexity: O(log exp) time, O(1) space.
func FastPower(base, exp, mod int64) (int64, error) {
	if exp < 0 {
		return 0, fmt.Errorf("%w: %d", ErrNegativeExponent, exp)
	}
	if mod < 1 || mod > MaxModulus {
		return 0, fmt.Errorf("%w: %d", ErrModulusOutOfRange, mod)
	}
	result := 1 % mod // not just 1: with mod = 1 the answer is 0
	b := ((base % mod) + mod) % mod
	for exp > 0 {
		if exp&1 == 1 {
			result = result * b % mod
		}
		b = b * b % mod
		exp >>= 1
	}
	return result, nil
}
