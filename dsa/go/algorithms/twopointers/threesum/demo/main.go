// Command demo finds every distinct triplet that sums to a target by
// sorting once and running two pointers for each first value; shows
// duplicate skipping and inputs with no triplet.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/twopointers/threesum/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/threesum"
)

func main() {
	fmt.Println("== Three sum ==")
	nums := []int{-1, 0, 1, 2, -1, -4}
	// Skipping a first value equal to the previous one stops repeated triplets.
	fmt.Printf("threeSum(%v, 0) -> %v\n", nums, threesum.ThreeSum(nums, 0))
	fmt.Printf("threeSum([0 0 0 0], 0) -> %v (one triplet, not four)\n", threesum.ThreeSum([]int{0, 0, 0, 0}, 0))
	fmt.Printf("threeSum([1 2 3 4 5], 9) -> %v\n", threesum.ThreeSum([]int{1, 2, 3, 4, 5}, 9))
	fmt.Printf("threeSum([1 2], 3) -> %v (fewer than three numbers)\n", threesum.ThreeSum([]int{1, 2}, 3))
	fmt.Println("errors -> none: no triplet is an empty result")
}
