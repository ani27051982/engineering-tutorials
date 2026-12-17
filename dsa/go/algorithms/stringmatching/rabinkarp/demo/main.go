// Command demo matches patterns with a rolling hash, shows the hash
// values, why candidates must be verified (hash collisions), and the
// empty-pattern error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/stringmatching/rabinkarp/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/rabinkarp"
)

func main() {
	fmt.Println("== Rabin-Karp ==")
	fmt.Printf("rabinKarpHash(abc) -> %d, rabinKarpHash(\"\") -> %d\n", rabinkarp.RabinKarpHash("abc"), rabinkarp.RabinKarpHash(""))
	// Sliding the window updates the hash in O(1): drop the left byte, add the right one.
	m, _ := rabinkarp.RabinKarpSearch("the cat sat on the mat", "at")
	fmt.Printf("rabinKarpSearch(\"the cat sat on the mat\", at) -> %v\n", m)
	m, _ = rabinkarp.RabinKarpSearch("aaaa", "aa")
	fmt.Printf("rabinKarpSearch(aaaa, aa) -> %v (overlapping)\n", m)

	// Equal hashes do not prove equal strings, so every candidate is verified.
	text, pattern := collision()
	cands, _ := rabinkarp.RabinKarpCandidates(text, pattern)
	verified, _ := rabinkarp.RabinKarpSearch(text, pattern)
	fmt.Printf("hash(%q) == hash(%q): %v\n", text, pattern, rabinkarp.RabinKarpHash(text) == rabinkarp.RabinKarpHash(pattern))
	fmt.Printf("candidates -> %v, verified matches -> %v (the candidate was a false positive)\n", cands, verified)

	if _, err := rabinkarp.RabinKarpSearch("abc", ""); err != nil {
		fmt.Printf("rabinKarpSearch(abc, \"\") -> error: %v\n", err)
	}
}

// collision returns two different strings with the same hash. They were
// found offline: their byte values differ by 7641 * Mod when read as base-256
// numbers, so they are equal modulo Mod. Any fixed modulus has such pairs.
func collision() (string, string) {
	return "hapyla", "anaaar"
}
