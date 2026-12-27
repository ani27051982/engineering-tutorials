// Package gcdlcm computes greatest common divisors with Euclid's algorithm
// and least common multiples from them.
//
// Author: Animesh Kumar Dubey
package gcdlcm

// abs returns |x|. (Overflow for math.MinInt64 is out of scope here.)
func abs(x int64) int64 {
	if x < 0 {
		return -x
	}
	return x
}

// GCD returns the greatest common divisor of a and b, always >= 0.
// gcd(a, 0) = |a| and gcd(0, 0) = 0. Negative inputs are fine.
//
// Euclid: gcd(a, b) = gcd(b, a mod b), because any common divisor of a and b
// also divides a - q*b = a mod b, and vice versa. The remainder shrinks at
// least by half every two steps, so the loop is logarithmic. Working on
// absolute values keeps the result non-negative (Go's % keeps the sign of
// the dividend, so -12 % 18 is -12).
//
// Complexity: O(log min(|a|, |b|)) time, O(1) space.
func GCD(a, b int64) int64 {
	a, b = abs(a), abs(b)
	for b != 0 {
		a, b = b, a%b
	}
	return a
}

// LCM returns the least common multiple of a and b, always >= 0; 0 if
// either is 0.
//
// lcm(a, b) = |a| / gcd(a, b) * |b|. Dividing FIRST keeps the intermediate
// value no larger than the result; computing |a*b| first can overflow even
// when the LCM itself fits (123456 * 789012 needs more than 32 bits).
//
// Range: the result must fit in an int64. There is no error return: an LCM
// above 2^63 - 1 wraps silently, so use math/big for inputs that large.
//
// Complexity: O(log min(|a|, |b|)) time, O(1) space.
func LCM(a, b int64) int64 {
	if a == 0 || b == 0 {
		return 0 // also avoids dividing by gcd(0, 0) = 0
	}
	return abs(a) / GCD(a, b) * abs(b)
}
