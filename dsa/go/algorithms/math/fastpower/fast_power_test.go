// Unit tests for fast_power.go in the fastpower package.
//
// Author: Animesh Kumar Dubey

package fastpower

import (
	"errors"
	"math/big"
	"math/rand"
	"testing"
)

func TestFastPower(t *testing.T) {
	cases := []struct{ base, exp, mod, want int64 }{
		{2, 10, 1000, 24},
		{2, 0, 7, 1},
		{0, 0, 7, 1}, // 0^0 = 1
		{0, 5, 7, 0},
		{5, 3, 1, 0}, // anything mod 1 is 0
		{0, 0, 1, 0},
		{-2, 3, 5, 2}, // -8 mod 5 = 2, never negative
		{-3, 2, 7, 2},
		{3, 200, 13, 9},
		{MaxModulus - 1, 2, MaxModulus, 1},
	}
	for _, c := range cases {
		if got, err := FastPower(c.base, c.exp, c.mod); err != nil || got != c.want {
			t.Errorf("FastPower(%d, %d, %d) = %d, %v; want %d", c.base, c.exp, c.mod, got, err, c.want)
		}
	}
}

// Large inputs are checked against math/big on random values.
func TestFastPowerMatchesBigInt(t *testing.T) {
	rng := rand.New(rand.NewSource(31))
	for i := 0; i < 500; i++ {
		base := rng.Int63n(1<<32) - 1<<31
		exp := rng.Int63n(1 << 31)
		mod := 1 + rng.Int63n(MaxModulus)
		want := new(big.Int).Exp(big.NewInt(base), big.NewInt(exp), big.NewInt(mod))
		want.Mod(want, big.NewInt(mod)) // Exp with a negative base may be negative
		if got, _ := FastPower(base, exp, mod); got != want.Int64() {
			t.Fatalf("FastPower(%d, %d, %d) = %d, want %d", base, exp, mod, got, want.Int64())
		}
	}
}

func TestFastPowerErrors(t *testing.T) {
	cases := []struct {
		base, exp, mod int64
		want           error
	}{
		{2, -1, 5, ErrNegativeExponent},
		{2, 3, 0, ErrModulusOutOfRange},
		{2, 3, -7, ErrModulusOutOfRange},
		{2, 3, MaxModulus + 1, ErrModulusOutOfRange},
	}
	for _, c := range cases {
		if _, err := FastPower(c.base, c.exp, c.mod); !errors.Is(err, c.want) {
			t.Errorf("FastPower(%d, %d, %d) error = %v, want %v", c.base, c.exp, c.mod, err, c.want)
		}
	}
}
