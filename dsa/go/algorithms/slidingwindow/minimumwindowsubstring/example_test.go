package minimumwindowsubstring_test

import (
	"fmt"

	"tutorials/dsa/algorithms/slidingwindow/minimumwindowsubstring"
)

// Example finds the shortest part of the text holding A, B and C.
func Example() {
	fmt.Println(minimumwindowsubstring.MinimumWindowSubstring("ADOBECODEBANC", "ABC"))
	// Output:
	// BANC
}
