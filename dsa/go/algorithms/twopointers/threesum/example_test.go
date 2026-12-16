package threesum_test

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/threesum"
)

// Example finds the zero-sum triplets of the classic input.
func Example() {
	fmt.Println(threesum.ThreeSum([]int{-1, 0, 1, 2, -1, -4}, 0))
	// Output:
	// [[-1 -1 2] [-1 0 1]]
}
