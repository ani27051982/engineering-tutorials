// Runnable examples for the kruskal package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package kruskal_test

import (
	"fmt"

	"tutorials/dsa/algorithms/minimumspanningtree/kruskal"
)

// Example chooses the cheapest set of cables that connects four offices.
func Example() {
	cables := [][]int{{0, 1, 4}, {1, 2, 2}, {0, 2, 5}, {2, 3, 1}, {1, 3, 3}}
	tree, _ := kruskal.Kruskal(4, cables)
	total := 0
	for _, e := range tree {
		total += e[2]
	}
	fmt.Println(tree, total)
	// Output:
	// [[2 3 1] [1 2 2] [0 1 4]] 7
}
