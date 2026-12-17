// Runnable examples for the sieve package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package sieve_test

import (
	"fmt"

	"tutorials/dsa/algorithms/math/sieve"
)

// Example lists the primes up to 30.
func Example() {
	fmt.Println(sieve.Sieve(30))
	// Output:
	// [2 3 5 7 11 13 17 19 23 29]
}
