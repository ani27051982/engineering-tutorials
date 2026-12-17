// Unit tests for the insertionsort package: example func.
//
// Author: Animesh Kumar Dubey

package insertionsort_test

import (
	"cmp"
	"fmt"

	"tutorials/dsa/algorithms/sorting/insertionsort"
)

// ExampleInsertionSortFunc sorts words by length; equal lengths keep their
// order.
func ExampleInsertionSortFunc() {
	words := []string{"pear", "fig", "kiwi", "yam"}
	byLen := func(a, b string) int { return cmp.Compare(len(a), len(b)) }
	fmt.Println(insertionsort.InsertionSortFunc(words, byLen))
	// Output:
	// [fig yam pear kiwi]
}
