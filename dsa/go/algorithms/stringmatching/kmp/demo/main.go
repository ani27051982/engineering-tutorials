// Command demo builds the KMP prefix function and uses it to find
// every occurrence of a pattern in linear time, including overlapping
// matches, and the empty-pattern error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/stringmatching/kmp/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/kmp"
)

func main() {
	fmt.Println("== Knuth-Morris-Pratt ==")
	// pi[i] = length of the longest proper prefix of pattern[:i+1] that is also its suffix.
	fmt.Printf("prefixFunction(aabaaab) -> %v\n", kmp.PrefixFunction("aabaaab"))
	fmt.Printf("prefixFunction(abcd) -> %v (no borders)\n", kmp.PrefixFunction("abcd"))
	// On a mismatch the text pointer never moves back; the pattern falls back to pi.
	m, _ := kmp.KMPSearch("ababcabcabababd", "ababd")
	fmt.Printf("kmpSearch(ababcabcabababd, ababd) -> %v\n", m)
	m, _ = kmp.KMPSearch("aaaaa", "aaa")
	fmt.Printf("kmpSearch(aaaaa, aaa) -> %v (overlapping)\n", m)
	m, _ = kmp.KMPSearch("abc", "d")
	fmt.Printf("kmpSearch(abc, d) -> %v\n", m)
	if _, err := kmp.KMPSearch("abc", ""); err != nil {
		fmt.Printf("kmpSearch(abc, \"\") -> error: %v\n", err)
	}
}
