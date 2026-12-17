// Command demo runs depth-first search on the same small graph as
// the BFS demo so the two orders can be compared, on a directed graph, and
// the error for a source outside the graph.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphtraversal/dfs/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/dfs"
)

func main() {
	fmt.Println("== Depth-first search ==")
	//   0 - 1 - 3
	//   |   |
	//   2 - 4      5 (isolated)
	edges := [][]int{{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 4}}
	fmt.Printf("edges %v, n = 6\n", edges)
	// DFS follows one branch as deep as it goes before backtracking.
	order, _ := dfs.DFS(6, edges, false, 0)
	fmt.Printf("dfs(undirected, source 0) -> %v (BFS gives [0 1 2 3 4])\n", order)
	order, _ = dfs.DFS(6, edges, true, 0)
	fmt.Printf("dfs(directed, source 0) -> %v\n", order)
	order, _ = dfs.DFS(1, [][]int{}, false, 0)
	fmt.Printf("dfs(one vertex, no edges) -> %v\n", order)
	if _, err := dfs.DFS(6, edges, false, -1); err != nil {
		fmt.Printf("dfs(source -1) -> error: %v\n", err)
	}
}
