// Command demo doubles a bound until it passes the target, then
// binary searches that window; shows a target near the front of a long slice.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/searching/exponentialsearch/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/exponentialsearch"
)

func main() {
	fmt.Println("== Exponential search ==")
	xs := []int{2, 3, 4, 10, 40, 41, 41, 80}
	fmt.Printf("exponentialSearch(%v, 10) -> %d\n", xs, exponentialsearch.ExponentialSearch(xs, 10))
	fmt.Printf("exponentialSearch(xs, 41) -> %d (leftmost duplicate)\n", exponentialsearch.ExponentialSearch(xs, 41))
	// Cost depends on the answer's position, not on the length.
	long := make([]int, 1_000_000)
	for i := range long {
		long[i] = 100 + 5*i
	}
	fmt.Printf("exponentialSearch(1e6 timestamps 100, 105, ..., 135) -> %d (bounds 1, 2, 4, 8 only)\n", exponentialsearch.ExponentialSearch(long, 135))
	fmt.Printf("exponentialSearch([], 1) -> %d (empty slice)\n", exponentialsearch.ExponentialSearch([]int{}, 1))
	fmt.Printf("exponentialSearch(xs, 5) -> %d (absent is -1, not an error)\n", exponentialsearch.ExponentialSearch(xs, 5))
}
