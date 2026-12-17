// Command demo finds the value that appears once when every other
// value appears twice, by XOR-ing everything so the pairs cancel; shows
// negatives and the empty-input error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/bitmanipulation/singlenumber/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/singlenumber"
)

func main() {
	fmt.Println("== Single number ==")
	for _, nums := range [][]int{
		{2, 2, 1},
		{4, 1, 2, 1, 2},
		{-3, 7, 7}, // two's-complement bits cancel the same way
		{9},
	} {
		// x ^ x = 0 and x ^ 0 = x, in any order.
		v, _ := singlenumber.SingleNumber(nums)
		fmt.Printf("singleNumber(%v) -> %d\n", nums, v)
	}
	if _, err := singlenumber.SingleNumber([]int{}); err != nil {
		fmt.Printf("singleNumber([]) -> error: %v\n", err)
	}
}
