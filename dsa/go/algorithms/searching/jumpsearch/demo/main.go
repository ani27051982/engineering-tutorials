// Command demo jumps through a sorted slice in sqrt(n) blocks, then
// scans one block; shows a hit, duplicates, a miss and the empty slice.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/searching/jumpsearch/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/jumpsearch"
)

func main() {
	fmt.Println("== Jump search ==")
	xs := []int{0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89, 144}
	// n = 13, so blocks of floor(sqrt(13)) = 3 elements.
	fmt.Printf("jumpSearch(%v, 55) -> %d\n", xs, jumpsearch.JumpSearch(xs, 55))
	fmt.Printf("jumpSearch(xs, 1) -> %d (leftmost duplicate)\n", jumpsearch.JumpSearch(xs, 1))
	fmt.Printf("jumpSearch(xs, 144) -> %d (last element)\n", jumpsearch.JumpSearch(xs, 144))
	fmt.Printf("jumpSearch([ant bee cat], cat) -> %d\n", jumpsearch.JumpSearch([]string{"ant", "bee", "cat"}, "cat"))
	fmt.Printf("jumpSearch([], 1) -> %d (empty slice)\n", jumpsearch.JumpSearch([]int{}, 1))
	fmt.Printf("jumpSearch(xs, 4) -> %d (absent is -1, not an error)\n", jumpsearch.JumpSearch(xs, 4))
}
