// Command demo scans unsorted slices of ints and strings with linear
// search, showing the first-match rule, a miss and the empty slice.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/searching/linearsearch/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/linearsearch"
)

func main() {
	fmt.Println("== Linear search ==")
	xs := []int{7, 3, 9, 3, 1}
	// No ordering needed: every element is checked left to right.
	fmt.Printf("linearSearch(%v, 9) -> %d\n", xs, linearsearch.LinearSearch(xs, 9))
	fmt.Printf("linearSearch(%v, 3) -> %d (first of two matches)\n", xs, linearsearch.LinearSearch(xs, 3))
	names := []string{"kim", "ana", "lee"}
	fmt.Printf("linearSearch(%v, lee) -> %d\n", names, linearsearch.LinearSearch(names, "lee"))
	fmt.Printf("linearSearch([], 1) -> %d (empty slice)\n", linearsearch.LinearSearch([]int{}, 1))
	fmt.Printf("linearSearch(%v, 42) -> %d (absent is -1, not an error)\n", xs, linearsearch.LinearSearch(xs, 42))
}
