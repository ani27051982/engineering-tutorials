//go:build regression

// Regression tests: algorithms math fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/math/fastpower"
	"tutorials/dsa/algorithms/math/gcdlcm"
	"tutorials/dsa/algorithms/math/modularinverse"
	"tutorials/dsa/algorithms/math/sieve"
)

// TestMoreFixtureMath runs algorithms/math.json, one section per algorithm
// folder. Values are decoded straight into int64 fields to stay exact.
func TestMoreFixtureMath(t *testing.T) {
	var f struct {
		GCDLCM []struct {
			A   int64 `json:"a"`
			B   int64 `json:"b"`
			GCD int64 `json:"gcd"`
			LCM int64 `json:"lcm"`
		} `json:"gcd_lcm"`
		Sieve []struct {
			N        int   `json:"n"`
			Expected []int `json:"expected"`
		} `json:"sieve"`
		FastPower []struct {
			Base     int64           `json:"base"`
			Exp      int64           `json:"exp"`
			Mod      int64           `json:"mod"`
			Expected json.RawMessage `json:"expected"`
		} `json:"fast_power"`
		ModInverse []struct {
			A        int64           `json:"a"`
			M        int64           `json:"m"`
			Expected json.RawMessage `json:"expected"`
		} `json:"mod_inverse"`
	}
	loadFixture(t, "algorithms/math.json", &f)
	if len(f.GCDLCM) == 0 || len(f.Sieve) == 0 || len(f.FastPower) == 0 || len(f.ModInverse) == 0 {
		t.Fatal("algorithms/math.json is missing a key")
	}

	for _, c := range f.GCDLCM {
		t.Run(fmt.Sprintf("gcd_lcm/%d/%d", c.A, c.B), func(t *testing.T) {
			if got := gcdlcm.GCD(c.A, c.B); got != c.GCD {
				t.Errorf("GCD = %d, want %d", got, c.GCD)
			}
			if got := gcdlcm.LCM(c.A, c.B); got != c.LCM {
				t.Errorf("LCM = %d, want %d", got, c.LCM)
			}
		})
	}
	for _, c := range f.Sieve {
		t.Run(fmt.Sprintf("sieve/%d", c.N), func(t *testing.T) {
			assertJSONEqual(t, "Sieve", sieve.Sieve(c.N), c.Expected)
		})
	}
	for _, c := range f.FastPower {
		t.Run(fmt.Sprintf("fast_power/%d^%d_mod_%d", c.Base, c.Exp, c.Mod), func(t *testing.T) {
			got, err := fastpower.FastPower(c.Base, c.Exp, c.Mod)
			moreCheck(t, "FastPower", got, err, c.Expected)
		})
	}
	for _, c := range f.ModInverse {
		t.Run(fmt.Sprintf("mod_inverse/%d/%d", c.A, c.M), func(t *testing.T) {
			got, err := modularinverse.ModInverse(c.A, c.M)
			moreCheck(t, "ModInverse", got, err, c.Expected)
		})
	}
}
