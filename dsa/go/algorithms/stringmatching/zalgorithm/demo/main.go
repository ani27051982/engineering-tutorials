// Command demo builds Z-arrays and uses one on pattern + separator +
// text to find every occurrence of a pattern, with overlapping matches and
// the empty-pattern error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/stringmatching/zalgorithm/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/zalgorithm"
)

func main() {
	fmt.Println("== Z-algorithm ==")
	// z[i] = length of the longest common prefix of s and s[i:]; z[0] = len(s).
	fmt.Printf("zArray(aabxaab) -> %v\n", zalgorithm.ZArray("aabxaab"))
	fmt.Printf("zArray(aaaa) -> %v\n", zalgorithm.ZArray("aaaa"))
	fmt.Printf("zArray(\"\") -> %v\n", zalgorithm.ZArray(""))
	// A match starts wherever z reaches len(pattern) in pattern + sep + text.
	m, _ := zalgorithm.ZSearch("baabaa", "aab")
	fmt.Printf("zSearch(baabaa, aab) -> %v\n", m)
	m, _ = zalgorithm.ZSearch("aaaaa", "aa")
	fmt.Printf("zSearch(aaaaa, aa) -> %v (overlapping)\n", m)
	if _, err := zalgorithm.ZSearch("abc", ""); err != nil {
		fmt.Printf("zSearch(abc, \"\") -> error: %v\n", err)
	}
}
