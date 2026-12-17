// Command demo finds strongly connected components with Tarjan's
// single DFS pass and low-link values, on the same graph as the Kosaraju
// demo, a self-loop, and the error for a bad vertex.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphordering/tarjan/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/tarjan"
)

func main() {
	fmt.Println("== Tarjan (strongly connected components) ==")
	edges := [][]int{{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 3}}
	// A vertex whose low-link equals its own index is the root of one SCC.
	scc, _ := tarjan.Tarjan(6, edges)
	fmt.Printf("edges %v, n = 6 -> %v (same groups as Kosaraju)\n", edges, scc)
	scc, _ = tarjan.Tarjan(2, [][]int{{0, 0}, {0, 1}})
	fmt.Printf("self-loop [[0 0] [0 1]] -> %v (a self-loop merges nothing)\n", scc)
	if _, err := tarjan.Tarjan(1, [][]int{{0, 1}}); err != nil {
		fmt.Printf("tarjan(n=1, [[0 1]]) -> error: %v\n", err)
	}
}
