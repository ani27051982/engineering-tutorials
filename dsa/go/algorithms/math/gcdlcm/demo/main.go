// Command demo computes greatest common divisors with Euclid's
// algorithm and least common multiples from them, including zero and
// negative inputs.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/math/gcdlcm/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/math/gcdlcm"
)

func main() {
	fmt.Println("== GCD and LCM ==")
	for _, p := range [][2]int64{{48, 18}, {17, 5}, {-12, 18}, {0, 7}, {0, 0}, {123456, 789012}} {
		// gcd(a, b) = gcd(b, a mod b); lcm divides by the gcd first to avoid overflow.
		fmt.Printf("gcd(%d, %d) -> %d, lcm -> %d\n", p[0], p[1], gcdlcm.GCD(p[0], p[1]), gcdlcm.LCM(p[0], p[1]))
	}
	fmt.Println("errors -> none: results are always >= 0, and anything with 0 is defined")
}
