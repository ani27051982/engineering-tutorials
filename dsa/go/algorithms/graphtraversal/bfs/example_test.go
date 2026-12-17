// Runnable examples for the bfs package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package bfs_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/bfs"
)

// Example lists friends by how many introductions away they are.
func Example() {
	// 0 knows 1 and 2; 1 knows 3; 4 knows nobody.
	edges := [][]int{{0, 1}, {0, 2}, {1, 3}}
	order, _ := bfs.BFS(5, edges, false, 0)
	fmt.Println(order)
	// Output:
	// [0 1 2 3]
}
