// Command demo finds the largest sum of k consecutive values by
// sliding a window (add the entering value, subtract the leaving one);
// shows all-negative input and the error for a bad k.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/slidingwindow/maxsumsubarray/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/slidingwindow/maxsumsubarray"
)

func main() {
	fmt.Println("== Maximum sum subarray of size k ==")
	xs := []int{2, 1, 5, 1, 3, 2}
	for _, k := range []int{1, 3, len(xs)} {
		s, _ := maxsumsubarray.MaxSumSubarray(xs, k)
		fmt.Printf("maxSumSubarray(%v, k=%d) -> %d\n", xs, k, s)
	}
	// The best starts at the first window, not 0, so negatives work.
	s, _ := maxsumsubarray.MaxSumSubarray([]int{-5, -2, -8, -1}, 2)
	fmt.Printf("maxSumSubarray([-5 -2 -8 -1], k=2) -> %d (all negative)\n", s)
	if _, err := maxsumsubarray.MaxSumSubarray(xs, 7); err != nil {
		fmt.Printf("maxSumSubarray(k=7 > len) -> error: %v\n", err)
	}
}
