// Command demo two-colours graphs: an even cycle is bipartite, an
// odd cycle is not, and a forest of separate pieces is coloured piece by
// piece; also the error for a bad vertex.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphtraversal/bipartitecheck/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/bipartitecheck"
)

func main() {
	fmt.Println("== Bipartite check ==")
	square := [][]int{{0, 1}, {1, 2}, {2, 3}, {3, 0}}
	ok, _ := bipartitecheck.IsBipartite(4, square)
	colours, _ := bipartitecheck.BipartiteColoring(4, square)
	fmt.Printf("isBipartite(square %v) -> %v, colouring %v\n", square, ok, colours)
	// An odd cycle forces two neighbours to share a colour.
	tri := [][]int{{0, 1}, {1, 2}, {2, 0}}
	ok, _ = bipartitecheck.IsBipartite(3, tri)
	colours, _ = bipartitecheck.BipartiteColoring(3, tri)
	fmt.Printf("isBipartite(triangle %v) -> %v, colouring %v (none exists)\n", tri, ok, colours)
	ok, _ = bipartitecheck.IsBipartite(5, [][]int{{0, 1}, {3, 4}})
	colours, _ = bipartitecheck.BipartiteColoring(5, [][]int{{0, 1}, {3, 4}})
	fmt.Printf("isBipartite(n=5, [[0 1] [3 4]]) -> %v, colouring %v (each piece starts at colour 0)\n", ok, colours)
	if _, err := bipartitecheck.IsBipartite(2, [][]int{{0, 2}}); err != nil {
		fmt.Printf("isBipartite(n=2, [[0 2]]) -> error: %v\n", err)
	}
}
