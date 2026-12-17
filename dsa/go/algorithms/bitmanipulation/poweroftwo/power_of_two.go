// Package poweroftwo tests whether an integer is a power of two with one
// bit operation.
//
// Author: Animesh Kumar Dubey
package poweroftwo

// IsPowerOfTwo reports whether n is 1, 2, 4, 8, ...: a positive number with
// exactly one 1 bit.
//
// n & (n - 1) clears the lowest set bit, so it is 0 exactly when n has at
// most one set bit. That alone would accept 0, hence the n > 0 test, which
// comes FIRST: it also rejects every negative number (including -2^31,
// whose two's-complement form has a single 1 bit) before any bit operation.
// The parentheses matter in C, Java and JavaScript, where == binds tighter
// than &; Go gives & higher precedence than ==, but writing them keeps the
// intent obvious.
//
// Complexity: O(1).
func IsPowerOfTwo(n int64) bool {
	return n > 0 && (n&(n-1)) == 0
}
