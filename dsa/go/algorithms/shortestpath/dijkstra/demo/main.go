// Command demo computes single-source shortest distances with
// Dijkstra's algorithm on a weighted graph, shows an unreachable vertex and
// the error for a negative edge weight.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/shortestpath/dijkstra/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/shortestpath/dijkstra"
)

func main() {
	fmt.Println("== Dijkstra ==")
	// [u, v, w]: the direct edge 0->2 costs 9, but 0->1->2 costs 4 + 2 = 6.
	edges := [][]int{{0, 1, 4}, {0, 2, 9}, {1, 2, 2}, {1, 3, 7}, {2, 3, 1}}
	dist, _ := dijkstra.Dijkstra(5, edges, true, 0)
	fmt.Printf("edges %v, n = 5\n", edges)
	fmt.Printf("dijkstra(directed, source 0) -> %v\n", dist)
	fmt.Println("  (dist[3] = 7 via 0->1->2->3; vertex 4 is unreachable, shown as -1)")
	dist, _ = dijkstra.Dijkstra(5, edges, false, 3)
	fmt.Printf("dijkstra(undirected, source 3) -> %v\n", dist)
	// A negative edge breaks the "settled vertices are final" argument.
	if _, err := dijkstra.Dijkstra(2, [][]int{{0, 1, -1}}, true, 0); err != nil {
		fmt.Printf("dijkstra([[0 1 -1]]) -> error: %v\n", err)
	}
}
