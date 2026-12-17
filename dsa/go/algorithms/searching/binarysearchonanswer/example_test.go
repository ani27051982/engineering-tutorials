// Runnable examples for the binarysearchonanswer package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package binarysearchonanswer_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/binarysearchonanswer"
)

// Example computes integer square roots by searching for the answer.
func Example() {
	r, _ := binarysearchonanswer.IntSqrt(99)
	fmt.Println(r)
	_, err := binarysearchonanswer.IntSqrt(-4)
	fmt.Println(err)
	// Output:
	// 9
	// negative input
}
