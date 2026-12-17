// Command demo orders tasks by reversing the DFS finish order, on
// the same graph as the Kahn demo, shows that a cycle gives an empty order,
// and the error for a bad vertex.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphordering/topologicalsortdfs/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/topologicalsortdfs"
)

func main() {
	fmt.Println("== Topological sort (DFS) ==")
	// 0 = fetch, 1 = compile, 2 = test, 3 = package, 4 = docs
	edges := [][]int{{0, 1}, {1, 2}, {1, 3}, {2, 3}, {0, 4}}
	// A vertex finishes only after everything it points to, so reversed finish order is valid.
	order, _ := topologicalsortdfs.TopologicalSort(5, edges)
	fmt.Printf("edges %v -> order %v (valid, may differ from Kahn's)\n", edges, order)
	order, _ = topologicalsortdfs.TopologicalSort(3, [][]int{})
	fmt.Printf("no edges, n = 3 -> %v\n", order)
	// A back edge to a vertex still on the DFS stack means a cycle.
	order, _ = topologicalsortdfs.TopologicalSort(3, [][]int{{0, 1}, {1, 2}, {2, 0}})
	fmt.Printf("cycle [[0 1] [1 2] [2 0]] -> %v (no order exists)\n", order)
	if _, err := topologicalsortdfs.TopologicalSort(-1, [][]int{}); err != nil {
		fmt.Printf("topologicalSort(n=-1) -> error: %v\n", err)
	}
}
