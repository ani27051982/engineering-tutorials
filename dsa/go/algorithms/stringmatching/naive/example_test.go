package naive_test

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/naive"
)

// Example finds overlapping matches.
func Example() {
	fmt.Println(naive.NaiveSearch("abababa", "aba"))
	// Output:
	// [0 2 4] <nil>
}
