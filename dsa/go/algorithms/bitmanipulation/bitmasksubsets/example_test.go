package bitmasksubsets_test

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/bitmasksubsets"
)

// Example lists the subsets of three items in mask order.
func Example() {
	fmt.Println(bitmasksubsets.BitmaskSubsets([]int{1, 2, 3}))
	// Output:
	// [[] [1] [2] [1 2] [3] [1 3] [2 3] [1 2 3]] <nil>
}
