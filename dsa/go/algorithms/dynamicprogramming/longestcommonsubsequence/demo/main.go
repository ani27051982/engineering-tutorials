// Command demo computes the length of the longest common
// subsequence of string pairs, including Unicode text and empty strings.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/dynamicprogramming/longestcommonsubsequence/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/longestcommonsubsequence"
)

func main() {
	fmt.Println("== Longest common subsequence ==")
	pairs := [][2]string{
		{"abcde", "ace"},            // "ace": characters keep their order but may skip
		{"AGGTAB", "GXTXAYB"},       // "GTAB"
		{"abc", "def"},              // nothing in common
		{"naïve café", "nave cafe"}, // runes, not bytes: ï and é are one character each
		{"", "abc"},                 // empty string
	}
	for _, p := range pairs {
		fmt.Printf("lcs(%q, %q) -> %d\n", p[0], p[1], longestcommonsubsequence.LCS(p[0], p[1]))
	}
	fmt.Println("errors -> none: any two strings have an LCS, possibly of length 0")
}
