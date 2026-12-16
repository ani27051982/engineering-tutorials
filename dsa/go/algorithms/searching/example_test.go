package searching_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching"
)

// Example contrasts BinarySearch (where is it?) with LowerBound (where would
// it go?).
func Example() {
	sorted := []int{10, 20, 20, 20, 30}
	fmt.Println(searching.BinarySearch(sorted, 20)) // leftmost of the three
	fmt.Println(searching.BinarySearch(sorted, 25)) // absent
	fmt.Println(searching.LowerBound(sorted, 25))   // insertion point

	r, _ := searching.IntSqrt(99)
	fmt.Println(r)
	// Output:
	// 1
	// -1
	// 4
	// 9
}
