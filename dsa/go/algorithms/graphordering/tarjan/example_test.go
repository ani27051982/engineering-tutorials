// Runnable examples for the tarjan package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package tarjan_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/tarjan"
)

// Example finds modules that import each other in a cycle and so must be
// built together.
func Example() {
	// 0 app -> 1 auth <-> 2 users, 2 users -> 3 db
	imports := [][]int{{0, 1}, {1, 2}, {2, 1}, {2, 3}}
	sccs, _ := tarjan.Tarjan(4, imports)
	fmt.Println(sccs)
	// Output:
	// [[0] [1 2] [3]]
}
