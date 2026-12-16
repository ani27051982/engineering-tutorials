package dynamicprogramming_test

import (
	"fmt"

	dp "tutorials/dsa/algorithms/dynamicprogramming"
)

// Example runs each classic DP problem once.
func Example() {
	f, _ := dp.FibonacciBottomUp(50)
	fmt.Println(f)
	fmt.Println(dp.CoinChange([]int{1, 5, 10, 25}, 63)) // 25+25+10+1+1+1
	fmt.Println(dp.LCS("kitten", "sitting"))
	best, _ := dp.Knapsack([]int{1, 3, 4}, []int{15, 20, 30}, 4)
	fmt.Println(best) // weights 1+3 (value 35) beat weight 4 alone (value 30)
	// Output:
	// 12586269025
	// 6
	// 4
	// 35
}
