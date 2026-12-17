// Runnable examples for the kosaraju package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package kosaraju_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/kosaraju"
)

// Example finds groups of web pages that all link to each other (directly
// or through other pages in the group).
func Example() {
	links := [][]int{{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 3}}
	sccs, _ := kosaraju.Kosaraju(5, links)
	fmt.Println(sccs)
	// Output:
	// [[0 1 2] [3 4]]
}
