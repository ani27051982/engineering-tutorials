// Command demo runs breadth-first search on a small undirected
// graph and on its directed version, shows an isolated vertex, and the error
// for a source outside the graph.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphtraversal/bfs/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/bfs"
)

func main() {
	fmt.Println("== Breadth-first search ==")
	//   0 - 1 - 3
	//   |   |
	//   2 - 4      5 (isolated)
	edges := [][]int{{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 4}}
	fmt.Printf("edges %v, n = 6\n", edges)
	// The queue makes BFS visit vertices in order of distance from the source.
	order, _ := bfs.BFS(6, edges, false, 0)
	fmt.Printf("bfs(undirected, source 0) -> %v (5 is never reached)\n", order)
	order, _ = bfs.BFS(6, edges, true, 1)
	fmt.Printf("bfs(directed, source 1) -> %v (edges only go one way)\n", order)
	order, _ = bfs.BFS(6, edges, false, 5)
	fmt.Printf("bfs(undirected, source 5) -> %v (isolated vertex)\n", order)
	if _, err := bfs.BFS(6, edges, false, 9); err != nil {
		fmt.Printf("bfs(source 9) -> error: %v\n", err)
	}
}
