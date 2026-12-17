// Runnable examples for the modularinverse package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package modularinverse_test

import (
	"fmt"

	"tutorials/dsa/algorithms/math/modularinverse"
)

// Example: 3 * 4 = 12 ≡ 1 (mod 11); 2 has no inverse modulo 4.
func Example() {
	fmt.Println(modularinverse.ModInverse(3, 11))
	_, err := modularinverse.ModInverse(2, 4)
	fmt.Println(err)
	// Output:
	// 4 <nil>
	// no inverse: a and m are not coprime: gcd(2, 4) = 2
}
