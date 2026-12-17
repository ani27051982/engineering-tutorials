// Command demo finds the shortest window of s that contains every
// character of t (with multiplicity) by growing the right end and shrinking
// the left end; shows repeats, case-sensitivity and no answer.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/slidingwindow/minimumwindowsubstring/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/slidingwindow/minimumwindowsubstring"
)

func main() {
	fmt.Println("== Minimum window substring ==")
	cases := [][2]string{
		{"ADOBECODEBANC", "ABC"},
		{"aaflslflsldkalskaaa", "aaa"}, // t needs three a's
		{"a", "aa"},                    // not enough copies: no window
		{"abc", "C"},                   // case-sensitive
		{"abc", ""},                    // empty t
	}
	for _, c := range cases {
		// Grow right until nothing is missing, then shrink left while still valid.
		fmt.Printf("minWindow(%q, %q) -> %q\n", c[0], c[1], minimumwindowsubstring.MinimumWindowSubstring(c[0], c[1]))
	}
	fmt.Println("errors -> none: no window is the empty string")
}
