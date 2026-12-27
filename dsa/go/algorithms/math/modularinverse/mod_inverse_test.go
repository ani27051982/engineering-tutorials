// Unit tests for mod_inverse.go in the modularinverse package.
//
// Author: Animesh Kumar Dubey

package modularinverse

import (
	"errors"
	"math"
	"testing"
)

func TestModInverse(t *testing.T) {
	cases := []struct{ a, m, want int64 }{
		{3, 11, 4},
		{10, 17, 12},
		{1, 2, 1},
		{-3, 11, 7}, // -3 ≡ 8, 8*7 = 56 ≡ 1
		{14, 11, 4}, // 14 ≡ 3
		{7, 1_000_000_007, 142857144},
		{2, 3, 2},
	}
	for _, c := range cases {
		if got, err := ModInverse(c.a, c.m); err != nil || got != c.want {
			t.Errorf("ModInverse(%d, %d) = %d, %v; want %d", c.a, c.m, got, err, c.want)
		}
	}
}

// For every a coprime to m, a * inverse ≡ 1; for every other a, an error.
func TestModInverseExhaustive(t *testing.T) {
	gcd := func(a, b int64) int64 {
		for b != 0 {
			a, b = b, a%b
		}
		return a
	}
	for m := int64(2); m <= 60; m++ {
		for a := -m; a <= 2*m; a++ {
			x, err := ModInverse(a, m)
			r := ((a % m) + m) % m
			if gcd(r, m) == 1 {
				if err != nil || x < 1 || x >= m || r*x%m != 1 {
					t.Fatalf("ModInverse(%d, %d) = %d, %v", a, m, x, err)
				}
			} else if !errors.Is(err, ErrNotInvertible) {
				t.Fatalf("ModInverse(%d, %d) = %d, %v; want ErrNotInvertible", a, m, x, err)
			}
		}
	}
}

func TestModInverseErrors(t *testing.T) {
	cases := []struct {
		a, m int64
		want error
	}{
		{2, 4, ErrNotInvertible},
		{6, 9, ErrNotInvertible},
		{0, 5, ErrNotInvertible},
		{5, 1, ErrModulusTooSmall},
		{5, 0, ErrModulusTooSmall},
		{5, -7, ErrModulusTooSmall},
	}
	for _, c := range cases {
		if _, err := ModInverse(c.a, c.m); !errors.Is(err, c.want) {
			t.Errorf("ModInverse(%d, %d) error = %v, want %v", c.a, c.m, err, c.want)
		}
	}
}

// (a % m) + m does not fit in an int64 when m is close to the top of the
// range, so it must not be used to normalise.
func TestModInverseHugeModulus(t *testing.T) {
	const m = math.MaxInt64
	for _, a := range []int64{m - 1, -1} { // (-1) * (-1) = 1
		if x, err := ModInverse(a, m); err != nil || x != m-1 {
			t.Errorf("ModInverse(%d, %d) = %d, %v; want %d", a, int64(m), x, err, int64(m-1))
		}
	}
}
