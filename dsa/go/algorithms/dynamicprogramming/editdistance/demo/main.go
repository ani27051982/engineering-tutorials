// Command demo computes the Levenshtein edit distance between word
// pairs, including identical words, case differences and empty strings.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/dynamicprogramming/editdistance/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/editdistance"
)

func main() {
	fmt.Println("== Edit distance ==")
	pairs := [][2]string{
		{"kitten", "sitting"}, // k->s, e->i, insert g
		{"horse", "ros"},      // replace h, delete r, delete e
		{"flaw", "lawn"},      // delete f, insert n
		{"same", "same"},      // nothing to do
		{"Apple", "apple"},    // case-sensitive: one substitution
		{"", "abc"},           // insert everything
	}
	for _, p := range pairs {
		fmt.Printf("editDistance(%q, %q) -> %d\n", p[0], p[1], editdistance.EditDistance(p[0], p[1]))
	}
	fmt.Println("errors -> none: any string can be turned into any other")
}
