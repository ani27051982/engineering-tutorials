// Command demo checks sentences for palindromes with pointers from
// both ends, skipping anything that is not an ASCII letter or digit and
// ignoring case.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/twopointers/validpalindrome/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/validpalindrome"
)

func main() {
	fmt.Println("== Valid palindrome ==")
	for _, s := range []string{
		"A man, a plan, a canal: Panama",
		"race a car",
		"No 'x' in Nixon",
		"12321",
		"",    // nothing to compare: a palindrome
		".,!", // only skipped characters
	} {
		fmt.Printf("isPalindrome(%q) -> %v\n", s, validpalindrome.IsPalindrome(s))
	}
	fmt.Println("errors -> none: every string is either a palindrome or not")
}
