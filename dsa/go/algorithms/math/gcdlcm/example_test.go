package gcdlcm_test

import (
	"fmt"

	"tutorials/dsa/algorithms/math/gcdlcm"
)

// Example computes both for a classic pair and for negatives.
func Example() {
	fmt.Println(gcdlcm.GCD(12, 18), gcdlcm.LCM(12, 18))
	fmt.Println(gcdlcm.GCD(-12, 18), gcdlcm.LCM(0, 5))
	// Output:
	// 6 36
	// 6 0
}
