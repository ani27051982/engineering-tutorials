// Command demo lists primes with the sieve of Eratosthenes, which
// crosses out multiples starting at p*p, and shows inputs below 2.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/math/sieve/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/math/sieve"
)

func main() {
	fmt.Println("== Sieve of Eratosthenes ==")
	fmt.Printf("sieve(30) -> %v\n", sieve.Sieve(30))
	// Smaller multiples of p were already crossed out by a smaller prime factor.
	fmt.Printf("sieve(2) -> %v (2 is the first prime)\n", sieve.Sieve(2))
	ps := sieve.Sieve(100_000)
	fmt.Printf("sieve(100000) -> %d primes, the last is %d\n", len(ps), ps[len(ps)-1])
	fmt.Printf("sieve(1) -> %v, sieve(-5) -> %v (no primes below 2)\n", sieve.Sieve(1), sieve.Sieve(-5))
	fmt.Println("errors -> none: n < 2 gives an empty list")
}
