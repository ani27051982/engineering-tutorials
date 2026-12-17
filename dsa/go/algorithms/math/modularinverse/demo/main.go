// Command demo finds modular inverses with the extended Euclidean
// algorithm, checks them by multiplying back, and shows the not-invertible
// and modulus errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/math/modularinverse/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/math/modularinverse"
)

func main() {
	fmt.Println("== Modular inverse ==")
	for _, c := range [][2]int64{{3, 11}, {10, 17}, {-3, 11}, {1, 2}} {
		x, _ := modularinverse.ModInverse(c[0], c[1])
		// The check: a * x leaves remainder 1 (after moving a into [0, m)).
		check := ((c[0]%c[1] + c[1]) % c[1] * x) % c[1]
		fmt.Printf("modInverse(%d, %d) -> %d (check: a*x mod m = %d)\n", c[0], c[1], x, check)
	}
	// An inverse exists only when gcd(a, m) = 1.
	if _, err := modularinverse.ModInverse(6, 9); err != nil {
		fmt.Printf("modInverse(6, 9) -> error: %v\n", err)
	}
	if _, err := modularinverse.ModInverse(3, 1); err != nil {
		fmt.Printf("modInverse(3, 1) -> error: %v\n", err)
	}
}
