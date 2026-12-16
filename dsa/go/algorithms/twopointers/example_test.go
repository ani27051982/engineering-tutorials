package twopointers_test

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers"
)

// Example runs each two-pointer problem once.
func Example() {
	prices := []int{3, 8, 12, 15, 21}
	fmt.Println(twopointers.PairSum(prices, 27)) // 12 + 15
	fmt.Println(twopointers.RemoveDuplicates([]int{1, 1, 2, 3, 3}))
	fmt.Println(twopointers.IsPalindrome("Was it a car or a cat I saw?"))
	fmt.Println(twopointers.MaxArea([]int{1, 8, 6, 2, 5, 4, 8, 3, 7}))
	// Output:
	// [2 3]
	// [1 2 3]
	// true
	// 49
}
