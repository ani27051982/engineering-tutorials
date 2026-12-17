// Runnable examples for the kmp package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package kmp_test

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/kmp"
)

// Example shows the prefix function and an overlapping search.
func Example() {
	fmt.Println(kmp.PrefixFunction("abab"))
	fmt.Println(kmp.KMPSearch("abababab", "abab"))
	// Output:
	// [0 0 1 2]
	// [0 2 4] <nil>
}
