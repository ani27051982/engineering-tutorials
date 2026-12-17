// Runnable examples for the prim package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package prim_test

import (
	"fmt"

	"tutorials/dsa/algorithms/minimumspanningtree/prim"
)

// Example grows the cheapest pipe network out from the pumping station
// (vertex 0).
func Example() {
	pipes := [][]int{{0, 1, 4}, {1, 2, 2}, {0, 2, 5}, {2, 3, 1}, {1, 3, 3}}
	tree, _ := prim.Prim(4, pipes)
	fmt.Println(tree)
	// Output:
	// [[0 1 4] [1 2 2] [2 3 1]]
}
