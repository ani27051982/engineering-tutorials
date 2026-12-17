// Command demo guesses the position from the values at the ends of
// the range; shows evenly spaced ids, equal values, a miss and an empty slice.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/searching/interpolationsearch/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/interpolationsearch"
)

func main() {
	fmt.Println("== Interpolation search ==")
	ids := []int{1000, 1010, 1020, 1030, 1040, 1050, 1060}
	// Evenly spaced values: the first guess lands right on the answer.
	fmt.Printf("interpolationSearch(%v, 1050) -> %d\n", ids, interpolationsearch.InterpolationSearch(ids, 1050))
	fmt.Printf("interpolationSearch(ids, 1000) -> %d (first element)\n", interpolationsearch.InterpolationSearch(ids, 1000))
	// All equal: the formula would divide by zero, so the lesson probes lo instead.
	fmt.Printf("interpolationSearch([7 7 7], 7) -> %d (leftmost, no division by zero)\n", interpolationsearch.InterpolationSearch([]int{7, 7, 7}, 7))
	skew := []int{1, 2, 3, 4, 5, 1_000_000}
	fmt.Printf("interpolationSearch(%v, 5) -> %d (skewed values need more probes)\n", skew, interpolationsearch.InterpolationSearch(skew, 5))
	fmt.Printf("interpolationSearch([], 1) -> %d (empty slice)\n", interpolationsearch.InterpolationSearch([]int{}, 1))
	fmt.Printf("interpolationSearch(ids, 1055) -> %d (absent is -1, not an error)\n", interpolationsearch.InterpolationSearch(ids, 1055))
}
