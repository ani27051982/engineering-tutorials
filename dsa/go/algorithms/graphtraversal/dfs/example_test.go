// Runnable examples for the dfs package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package dfs_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/dfs"
)

// Example explores a small maze of rooms as deep as possible before
// backtracking.
func Example() {
	// Room 0 opens to 1 and 2; room 1 opens to 3.
	order, _ := dfs.DFS(4, [][]int{{0, 1}, {0, 2}, {1, 3}}, true, 0)
	fmt.Println(order)
	// Output:
	// [0 1 3 2]
}
