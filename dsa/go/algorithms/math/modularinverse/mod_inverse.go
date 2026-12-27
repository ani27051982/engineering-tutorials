// Package modularinverse finds the inverse of a number modulo m with the
// extended Euclidean algorithm.
//
// Author: Animesh Kumar Dubey
package modularinverse

import (
	"errors"
	"fmt"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrModulusTooSmall is returned for m < 2 (modulo 1 every number is 0
	// and there is no 1 to reach).
	ErrModulusTooSmall = errors.New("modulus must be at least 2")
	// ErrNotInvertible is returned when gcd(a, m) != 1, including a ≡ 0.
	ErrNotInvertible = errors.New("no inverse: a and m are not coprime")
)

// ModInverse returns the x in [1, m) with a*x ≡ 1 (mod m).
//
// The inverse exists exactly when gcd(a, m) = 1. The extended Euclidean
// algorithm keeps, next to each remainder r of Euclid's algorithm, a
// coefficient t with r ≡ a*t (mod m). When the remainder reaches gcd = 1,
// its t is the inverse. t can come out negative, so it is moved into
// [0, m) at the end. A negative a is first reduced into [0, m).
//
// Complexity: O(log m) time, O(1) space.
func ModInverse(a, m int64) (int64, error) {
	if m < 2 {
		return 0, fmt.Errorf("%w: %d", ErrModulusTooSmall, m)
	}
	a = floorMod(a, m)
	// Invariants: oldR ≡ a*oldT and r ≡ a*t (mod m).
	oldR, r := m, a
	oldT, t := int64(0), int64(1)
	for r != 0 {
		q := oldR / r
		oldR, r = r, oldR-q*r
		oldT, t = t, oldT-q*t
	}
	if oldR != 1 { // oldR is gcd(a, m)
		return 0, fmt.Errorf("%w: gcd(%d, %d) = %d", ErrNotInvertible, a, m, oldR)
	}
	return floorMod(oldT, m), nil
}

// floorMod returns x mod m in [0, m). The usual ((x % m) + m) % m overflows
// an int64 when m is above 2^62; adding m only to a negative remainder never
// does.
func floorMod(x, m int64) int64 {
	r := x % m
	if r < 0 {
		r += m
	}
	return r
}
