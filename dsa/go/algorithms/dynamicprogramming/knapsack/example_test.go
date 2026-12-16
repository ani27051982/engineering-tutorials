package knapsack_test

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/knapsack"
)

// Example packs a bag where the heaviest item is not the best choice.
func Example() {
	best, _ := knapsack.Knapsack([]int{1, 3, 4}, []int{15, 20, 30}, 4)
	fmt.Println(best) // weights 1+3 (value 35) beat weight 4 alone (value 30)
	// Output:
	// 35
}
