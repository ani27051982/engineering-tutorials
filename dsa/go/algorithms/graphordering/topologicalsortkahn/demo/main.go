// Command demo orders tasks with Kahn's algorithm (repeatedly take
// a vertex with no incoming edges), shows that a cycle gives an empty
// order, and the error for a bad vertex.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphordering/topologicalsortkahn/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/topologicalsortkahn"
)

func main() {
	fmt.Println("== Topological sort (Kahn) ==")
	// 0 = fetch, 1 = compile, 2 = test, 3 = package, 4 = docs
	edges := [][]int{{0, 1}, {1, 2}, {1, 3}, {2, 3}, {0, 4}}
	order, _ := topologicalsortkahn.TopologicalSort(5, edges)
	fmt.Printf("edges %v -> order %v (every edge u->v has u first)\n", edges, order)
	order, _ = topologicalsortkahn.TopologicalSort(3, [][]int{})
	fmt.Printf("no edges, n = 3 -> %v (ascending ids)\n", order)
	// In a cycle no vertex ever reaches in-degree 0, so nothing is output.
	order, _ = topologicalsortkahn.TopologicalSort(3, [][]int{{0, 1}, {1, 2}, {2, 0}})
	fmt.Printf("cycle [[0 1] [1 2] [2 0]] -> %v (no order exists)\n", order)
	if _, err := topologicalsortkahn.TopologicalSort(2, [][]int{{0, 7}}); err != nil {
		fmt.Printf("topologicalSort(n=2, [[0 7]]) -> error: %v\n", err)
	}
}
