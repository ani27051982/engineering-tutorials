// Runnable examples for the longestsubstringwithoutrepeats package, shown in
// its Go documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package longestsubstringwithoutrepeats_test

import (
	"fmt"

	"tutorials/dsa/algorithms/slidingwindow/longestsubstringwithoutrepeats"
)

// Example shows the leftmost longest window.
func Example() {
	s := longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats("pwwkew")
	fmt.Println(s, len(s))
	// Output:
	// wke 3
}
