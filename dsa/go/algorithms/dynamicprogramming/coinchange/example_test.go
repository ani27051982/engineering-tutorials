// Runnable examples for the coinchange package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package coinchange_test

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/coinchange"
)

// Example pays 63 cents with US coins, and shows where greedy would fail.
func Example() {
	fmt.Println(coinchange.CoinChange([]int{1, 5, 10, 25}, 63)) // 25+25+10+1+1+1
	fmt.Println(coinchange.CoinChange([]int{1, 3, 4}, 6))       // 3+3, greedy says 4+1+1
	fmt.Println(coinchange.CoinChange([]int{2}, 3))             // impossible
	// Output:
	// 6
	// 2
	// -1
}
