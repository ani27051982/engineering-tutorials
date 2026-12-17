// Runnable examples for the topologicalsortkahn package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package topologicalsortkahn_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/topologicalsortkahn"
)

// Example orders build steps that depend on each other.
func Example() {
	// 0 "fetch" -> 1 "build" -> 2 "test", and 0 -> 2.
	order, _ := topologicalsortkahn.TopologicalSort(3, [][]int{{0, 1}, {1, 2}, {0, 2}})
	fmt.Println(order)
	// A cycle has no valid order.
	cyclic, _ := topologicalsortkahn.TopologicalSort(2, [][]int{{0, 1}, {1, 0}})
	fmt.Println(cyclic)
	// Output:
	// [0 1 2]
	// []
}
