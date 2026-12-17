// Command demo finds the k-th smallest value without sorting
// everything, by partitioning and recursing into one side only; shows
// duplicates and the error for k out of range.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/divideandconquer/quickselect/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/quickselect"
)

func main() {
	fmt.Println("== Quickselect ==")
	xs := []int{7, 10, 4, 3, 20, 15}
	// k is 1-based: k = 1 is the minimum, k = len(xs) the maximum.
	for _, k := range []int{1, 3, len(xs)} {
		v, _ := quickselect.Quickselect(xs, k)
		fmt.Printf("quickselect(%v, k=%d) -> %d\n", xs, k, v)
	}
	fmt.Printf("input after the calls -> %v (works on a copy)\n", xs)
	v, _ := quickselect.Quickselect([]int{5, 1, 5, 5, 2}, 4)
	fmt.Printf("quickselect([5 1 5 5 2], k=4) -> %d (duplicates count separately)\n", v)
	if _, err := quickselect.Quickselect(xs, 0); err != nil {
		fmt.Printf("quickselect(k=0) -> error: %v\n", err)
	}
}
