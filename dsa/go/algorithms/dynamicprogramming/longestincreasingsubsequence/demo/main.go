// Command demo finds the length of the longest strictly
// increasing subsequence and one such subsequence, with duplicates, a
// decreasing input and the empty input.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/dynamicprogramming/longestincreasingsubsequence/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/longestincreasingsubsequence"
)

func main() {
	fmt.Println("== Longest increasing subsequence ==")
	for _, nums := range [][]int{
		{10, 9, 2, 5, 3, 7, 101, 18},
		{0, 1, 0, 3, 2, 3},
		{7, 7, 7, 7}, // strictly increasing: equal values do not extend it
		{5, 4, 3, 2, 1},
		{},
	} {
		// tails[k] = smallest tail of an increasing run of length k+1; binary search keeps it O(n log n).
		fmt.Printf("lis(%v) -> length %d, sequence %v\n", nums,
			longestincreasingsubsequence.LISLength(nums), longestincreasingsubsequence.LISSequence(nums))
	}
	fmt.Println("errors -> none: every input has an LIS, the empty one included")
}
