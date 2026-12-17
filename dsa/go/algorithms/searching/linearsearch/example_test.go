// Runnable examples for the linearsearch package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package linearsearch_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/linearsearch"
)

// Example finds the first match in an unsorted slice.
func Example() {
	names := []string{"kim", "ana", "lee", "ana"}
	fmt.Println(linearsearch.LinearSearch(names, "ana")) // first of the two
	fmt.Println(linearsearch.LinearSearch(names, "bo"))
	// Output:
	// 1
	// -1
}
