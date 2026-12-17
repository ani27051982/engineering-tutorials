//go:build regression

// Regression tests: algorithms math bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"testing"

	"tutorials/dsa/algorithms/math/fastpower"
	"tutorials/dsa/algorithms/math/gcdlcm"
	"tutorials/dsa/algorithms/math/modularinverse"
	"tutorials/dsa/algorithms/math/sieve"
)

// Named bug regressions for the math lessons.

// Bug: % of negative numbers gives a negative gcd.
func TestMoreGCDIsNonNegativeForNegativeInputs(t *testing.T) {
	if got := gcdlcm.GCD(-12, -18); got != 6 {
		t.Errorf("GCD(-12, -18) = %d, want 6", got)
	}
}

// Bug: a*b/gcd overflows 32 bits; dividing first keeps it exact.
func TestMoreLCMDividesBeforeMultiplying(t *testing.T) {
	if got := gcdlcm.LCM(123456, 789012); got != 8117355456 {
		t.Errorf("LCM = %d, want 8117355456", got)
	}
}

// Bug: lcm(0, 0) divides by gcd(0, 0) = 0.
func TestMoreLCMOfZerosIsZero(t *testing.T) {
	if got := gcdlcm.LCM(0, 0); got != 0 {
		t.Errorf("LCM(0, 0) = %d", got)
	}
}

// Bug: a < n bound leaves n itself out.
func TestMoreSieveIncludesNItself(t *testing.T) {
	if got := sieve.Sieve(97); len(got) == 0 || got[len(got)-1] != 97 {
		t.Errorf("Sieve(97) = %v, want it to end with 97", got)
	}
}

// Bugs: a negative base gives a negative result; mod 1 returns 1.
func TestMoreFastPowerNormalisesNegativeBaseAndModOne(t *testing.T) {
	if got, err := fastpower.FastPower(-2, 3, 5); err != nil || got != 2 {
		t.Errorf("FastPower(-2, 3, 5) = %d, %v; want 2", got, err)
	}
	if got, err := fastpower.FastPower(7, 0, 1); err != nil || got != 0 {
		t.Errorf("FastPower(7, 0, 1) = %d, %v; want 0", got, err)
	}
}

// Bug: returning the raw (negative) Bezout coefficient.
func TestMoreModInverseIsNormalisedIntoRange(t *testing.T) {
	if got, err := modularinverse.ModInverse(-3, 11); err != nil || got != 7 {
		t.Errorf("ModInverse(-3, 11) = %d, %v; want 7", got, err)
	}
}

// Bug: returning 0 or 1 instead of failing when gcd(a, m) != 1.
func TestMoreModInverseFailsWhenNotCoprime(t *testing.T) {
	if _, err := modularinverse.ModInverse(2, 4); !errors.Is(err, modularinverse.ErrNotInvertible) {
		t.Errorf("ModInverse(2, 4) error = %v", err)
	}
}
