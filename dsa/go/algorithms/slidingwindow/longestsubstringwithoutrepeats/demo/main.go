// Command demo finds the longest substring with no repeated
// character by growing a window and jumping its start past a repeat.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/slidingwindow/longestsubstringwithoutrepeats/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/slidingwindow/longestsubstringwithoutrepeats"
)

func main() {
	fmt.Println("== Longest substring without repeats ==")
	for _, s := range []string{
		"abcabcbb", // "abc", the leftmost of several
		"bbbbb",
		"pwwkew",
		"abba", // an old repeat before the window must not move the start back
		"",
	} {
		r := longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats(s)
		fmt.Printf("longestSubstring(%q) -> %q (length %d)\n", s, r, len(r))
	}
	fmt.Println("errors -> none: the empty string gives an empty answer")
}
