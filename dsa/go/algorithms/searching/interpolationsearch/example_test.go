// Runnable examples for the interpolationsearch package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package interpolationsearch_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/interpolationsearch"
)

// Example finds an employee id in an evenly spaced, sorted list of ids.
func Example() {
	ids := []int{1000, 1010, 1020, 1030, 1040, 1050, 1060}
	fmt.Println(interpolationsearch.InterpolationSearch(ids, 1050))
	// Output:
	// 5
}
