// Runnable examples for the longestcommonsubsequence package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package longestcommonsubsequence_test

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/longestcommonsubsequence"
)

// Example measures how much two words have in common, in order.
func Example() {
	fmt.Println(longestcommonsubsequence.LCS("kitten", "sitting")) // "ittn"
	fmt.Println(longestcommonsubsequence.LCS("AGGTAB", "GXTXAYB")) // "GTAB"
	// Output:
	// 4
	// 4
}
