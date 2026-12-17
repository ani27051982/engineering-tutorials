// Command demo finds strongly connected components with Kosaraju's
// two DFS passes (original graph, then reversed graph), including a DAG
// where every vertex is its own component, and the error for a bad vertex.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphordering/kosaraju/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphordering/kosaraju"
)

func main() {
	fmt.Println("== Kosaraju (strongly connected components) ==")
	// Two cycles 0->1->2->0 and 3->4->3, joined one way by 2->3, plus 5 alone.
	edges := [][]int{{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 3}}
	scc, _ := kosaraju.Kosaraju(6, edges)
	fmt.Printf("edges %v, n = 6 -> %v\n", edges, scc)
	// Without a way back, every vertex is a component on its own.
	scc, _ = kosaraju.Kosaraju(3, [][]int{{0, 1}, {1, 2}})
	fmt.Printf("chain [[0 1] [1 2]] -> %v\n", scc)
	scc, _ = kosaraju.Kosaraju(0, [][]int{})
	fmt.Printf("empty graph -> %v\n", scc)
	if _, err := kosaraju.Kosaraju(2, [][]int{{2, 0}}); err != nil {
		fmt.Printf("kosaraju(n=2, [[2 0]]) -> error: %v\n", err)
	}
}
