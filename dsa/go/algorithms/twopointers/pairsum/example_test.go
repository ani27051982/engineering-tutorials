// Runnable examples for the pairsum package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package pairsum_test

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/pairsum"
)

// Example finds two prices that use up a gift card exactly.
func Example() {
	prices := []int{3, 8, 12, 15, 21}
	fmt.Println(pairsum.PairSum(prices, 27)) // 12 + 15
	fmt.Println(pairsum.PairSum(prices, 4))  // no pair
	// Output:
	// [2 3]
	// []
}
