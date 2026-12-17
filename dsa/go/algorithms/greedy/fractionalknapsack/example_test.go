// Runnable examples for the fractionalknapsack package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package fractionalknapsack_test

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/fractionalknapsack"
)

// Example takes items 0 and 1 whole and two thirds of item 2.
func Example() {
	best, err := fractionalknapsack.FractionalKnapsack([]int{10, 20, 30}, []int{60, 100, 120}, 50)
	fmt.Println(best, err)
	// Output:
	// 240 <nil>
}
