// Runnable examples for the validpalindrome package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package validpalindrome_test

import (
	"fmt"

	"tutorials/dsa/algorithms/twopointers/validpalindrome"
)

// Example ignores case, spaces and punctuation.
func Example() {
	fmt.Println(validpalindrome.IsPalindrome("Was it a car or a cat I saw?"))
	fmt.Println(validpalindrome.IsPalindrome("race a car"))
	// Output:
	// true
	// false
}
