// Command demo finds every occurrence of a pattern by trying each
// start position, including overlapping matches, a miss, and the
// empty-pattern error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/stringmatching/naive/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/naive"
)

func main() {
	fmt.Println("== Naive string matching ==")
	// Each of the n - m + 1 starts is compared character by character: O(n*m).
	m, _ := naive.NaiveSearch("abracadabra", "abra")
	fmt.Printf("naiveSearch(abracadabra, abra) -> %v\n", m)
	m, _ = naive.NaiveSearch("aaaa", "aa")
	fmt.Printf("naiveSearch(aaaa, aa) -> %v (overlapping matches count)\n", m)
	m, _ = naive.NaiveSearch("hello", "xyz")
	fmt.Printf("naiveSearch(hello, xyz) -> %v\n", m)
	m, _ = naive.NaiveSearch("ab", "abc")
	fmt.Printf("naiveSearch(ab, abc) -> %v (pattern longer than text)\n", m)
	if _, err := naive.NaiveSearch("text", ""); err != nil {
		fmt.Printf("naiveSearch(text, \"\") -> error: %v\n", err)
	}
}
