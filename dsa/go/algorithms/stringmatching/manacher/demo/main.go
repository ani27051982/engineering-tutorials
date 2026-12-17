// Command demo finds the longest palindromic substring in linear
// time with Manacher's algorithm, for odd and even palindromes, ties and the
// empty string.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/stringmatching/manacher/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/manacher"
)

func main() {
	fmt.Println("== Manacher ==")
	for _, s := range []string{
		"babad", // "bab" and "aba" tie: the leftmost wins
		"cbbd",  // even length: the # separators give it a centre
		"forgeeksskeegfor",
		"abc", // every single character is a palindrome
		"Aa",  // case-sensitive
		"",
	} {
		fmt.Printf("manacher(%q) -> %q\n", s, manacher.Manacher(s))
	}
	fmt.Println("errors -> none: the empty string gives an empty answer")
}
