// Runnable examples for the manacher package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package manacher_test

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/manacher"
)

// Example finds an even-length palindrome.
func Example() {
	fmt.Println(manacher.Manacher("forgeeksskeegfor"))
	// Output:
	// geeksskeeg
}
