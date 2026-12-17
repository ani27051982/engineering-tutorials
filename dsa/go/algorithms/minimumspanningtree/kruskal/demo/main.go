// Command demo builds a minimum spanning tree with Kruskal's
// algorithm (sort edges, join trees with union-find), a spanning forest for a
// disconnected graph, and the error for a bad vertex.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/minimumspanningtree/kruskal/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/minimumspanningtree/kruskal"
)

func main() {
	fmt.Println("== Kruskal ==")
	edges := [][]int{{0, 1, 4}, {0, 2, 3}, {1, 2, 1}, {1, 3, 2}, {2, 3, 4}, {3, 4, 2}}
	mst, _ := kruskal.Kruskal(5, edges)
	fmt.Printf("edges %v, n = 5\n", edges)
	// Cheapest edges first; 2-3 (4) and 0-1 (4) are skipped because they would close a cycle.
	fmt.Printf("kruskal -> %v, total weight %d\n", mst, total(mst))
	forest, _ := kruskal.Kruskal(4, [][]int{{0, 1, 5}, {2, 3, 1}})
	fmt.Printf("kruskal(n=4, [[0 1 5] [2 3 1]]) -> %v (two components: a forest)\n", forest)
	if _, err := kruskal.Kruskal(2, [][]int{{0, 3, 1}}); err != nil {
		fmt.Printf("kruskal(n=2, [[0 3 1]]) -> error: %v\n", err)
	}
}

func total(es [][]int) int {
	s := 0
	for _, e := range es {
		s += e[2]
	}
	return s
}
