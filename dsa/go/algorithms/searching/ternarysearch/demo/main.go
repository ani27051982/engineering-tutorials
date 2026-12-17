// Command demo finds the peak of strictly unimodal slices with
// ternary search, including monotone slices, and the empty-slice error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/searching/ternarysearch/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/ternarysearch"
)

func main() {
	fmt.Println("== Ternary search ==")
	for _, xs := range [][]int{
		{1, 3, 8, 12, 9, 4, 2},
		{1, 2, 3, 4, 5}, // only rising: the peak is the last element
		{9, 7, 5},       // only falling: the peak is the first element
		{42},
	} {
		// Each step compares two third-points and drops a third of the range.
		i, _ := ternarysearch.TernarySearch(xs)
		fmt.Printf("ternarySearch(%v) -> peak at %d (value %d)\n", xs, i, xs[i])
	}
	if _, err := ternarysearch.TernarySearch([]int{}); err != nil {
		fmt.Printf("ternarySearch([]) -> error: %v\n", err)
	}
}
