// Runnable examples for the topologicalsortdfs package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package topologicalsortdfs_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/topologicalsortdfs"
)

// Example orders getting dressed: an edge u -> v means "u before v".
func Example() {
	// 0 socks, 1 shoes, 2 trousers, 3 belt
	rules := [][]int{{0, 1}, {2, 1}, {2, 3}}
	order, _ := topologicalsortdfs.TopologicalSort(4, rules)
	fmt.Println(order)
	// Output:
	// [2 3 0 1]
}
