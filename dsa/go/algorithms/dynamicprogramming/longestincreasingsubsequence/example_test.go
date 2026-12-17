// Runnable examples for the longestincreasingsubsequence package, shown in its
// Go documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package longestincreasingsubsequence_test

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/longestincreasingsubsequence"
)

// Example shows the length and the canonical subsequence.
func Example() {
	nums := []int{10, 9, 2, 5, 3, 7, 101, 18}
	fmt.Println(longestincreasingsubsequence.LISLength(nums))
	fmt.Println(longestincreasingsubsequence.LISSequence(nums))
	fmt.Println(longestincreasingsubsequence.LISLength([]int{7, 7, 7})) // strict
	// Output:
	// 4
	// [2 5 7 101]
	// 1
}
