// Command demo finds the two lines that hold the most water by
// starting with the widest pair and always moving the shorter line inward;
// shows equal heights and inputs with fewer than two lines.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/twopointers/containerwithmostwater/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/containerwithmostwater"
)

func main() {
	fmt.Println("== Container with most water ==")
	h := []int{1, 8, 6, 2, 5, 4, 8, 3, 7}
	// Lines 1 and 8: width 7, height min(8, 7) = 7.
	fmt.Printf("maxArea(%v) -> %d\n", h, containerwithmostwater.MaxArea(h))
	fmt.Printf("maxArea([4 4 4 4]) -> %d (equal heights: widest wins)\n", containerwithmostwater.MaxArea([]int{4, 4, 4, 4}))
	fmt.Printf("maxArea([1 1]) -> %d\n", containerwithmostwater.MaxArea([]int{1, 1}))
	fmt.Printf("maxArea([5]) -> %d (one line holds nothing)\n", containerwithmostwater.MaxArea([]int{5}))
	fmt.Println("errors -> none: too few lines simply hold 0")
}
