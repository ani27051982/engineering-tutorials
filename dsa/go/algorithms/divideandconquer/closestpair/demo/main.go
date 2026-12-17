// Command demo finds the squared distance between the two closest
// points by splitting on x and checking a narrow strip around the split;
// shows duplicate points and the error for fewer than two points.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/divideandconquer/closestpair/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/closestpair"
)

func main() {
	fmt.Println("== Closest pair of points ==")
	pts := []closestpair.Point{{2, 3}, {12, 30}, {40, 50}, {5, 1}, {12, 10}, {3, 4}}
	// Squared distances stay integers, so there is no float rounding.
	d, _ := closestpair.ClosestPair(pts)
	fmt.Printf("closestPair(%v) -> %d ((2,3) and (3,4): 1^2 + 1^2)\n", pts, d)
	// The closest pair here straddles the split line, so only the strip step finds it.
	d, _ = closestpair.ClosestPair([]closestpair.Point{{0, 0}, {10, 0}, {19, 0}, {21, 0}, {30, 0}, {40, 0}})
	fmt.Printf("closestPair(x = 0, 10, 19, 21, 30, 40 on a line) -> %d\n", d)
	d, _ = closestpair.ClosestPair([]closestpair.Point{{1, 1}, {7, 7}, {1, 1}})
	fmt.Printf("closestPair with a duplicate point -> %d\n", d)
	if _, err := closestpair.ClosestPair([]closestpair.Point{{0, 0}}); err != nil {
		fmt.Printf("closestPair([[0 0]]) -> error: %v\n", err)
	}
}
