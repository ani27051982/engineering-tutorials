// Command demo builds a minimum spanning tree with Prim's
// algorithm (grow one tree from the cheapest edge leaving it) on the same
// graph as the Kruskal demo, a disconnected graph, and the error for a bad
// edge.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/minimumspanningtree/prim/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/minimumspanningtree/prim"
)

func main() {
	fmt.Println("== Prim ==")
	edges := [][]int{{0, 1, 4}, {0, 2, 3}, {1, 2, 1}, {1, 3, 2}, {2, 3, 4}, {3, 4, 2}}
	mst, _ := prim.Prim(5, edges)
	fmt.Printf("edges %v, n = 5\n", edges)
	// Same total weight as Kruskal; the edges come out in the order the tree grew.
	fmt.Printf("prim -> %v, total weight %d\n", mst, total(mst))
	forest, _ := prim.Prim(4, [][]int{{0, 1, 5}, {2, 3, 1}})
	fmt.Printf("prim(n=4, [[0 1 5] [2 3 1]]) -> %v (restarts in each component)\n", forest)
	if _, err := prim.Prim(2, [][]int{{0}}); err != nil {
		fmt.Printf("prim(n=2, [[0]]) -> error: %v\n", err)
	}
}

func total(es [][]int) int {
	s := 0
	for _, e := range es {
		s += e[2]
	}
	return s
}
