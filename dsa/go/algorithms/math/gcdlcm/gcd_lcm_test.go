// Unit tests for gcd_lcm.go in the gcdlcm package.
//
// Author: Animesh Kumar Dubey

package gcdlcm

import "testing"

func TestGCDAndLCM(t *testing.T) {
	cases := []struct{ a, b, gcd, lcm int64 }{
		{12, 18, 6, 36},
		{18, 12, 6, 36},
		{7, 13, 1, 91},
		{0, 0, 0, 0},
		{0, 5, 5, 0},
		{5, 0, 5, 0},
		{-12, 18, 6, 36},
		{12, -18, 6, 36},
		{-12, -18, 6, 36},
		{1, 1, 1, 1},
		{123456, 789012, 12, 8117355456}, // a*b overflows 32 bits
		{17, 17, 17, 17},
	}
	for _, c := range cases {
		if got := GCD(c.a, c.b); got != c.gcd {
			t.Errorf("GCD(%d, %d) = %d, want %d", c.a, c.b, got, c.gcd)
		}
		if got := LCM(c.a, c.b); got != c.lcm {
			t.Errorf("LCM(%d, %d) = %d, want %d", c.a, c.b, got, c.lcm)
		}
	}
}

// gcd * lcm == |a * b| for small values.
func TestGCDTimesLCM(t *testing.T) {
	for a := int64(-30); a <= 30; a++ {
		for b := int64(-30); b <= 30; b++ {
			if GCD(a, b)*LCM(a, b) != abs(a*b) {
				t.Fatalf("a=%d b=%d", a, b)
			}
		}
	}
}
