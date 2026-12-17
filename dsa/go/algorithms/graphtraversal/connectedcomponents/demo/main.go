// Command demo groups the vertices of an undirected graph into
// connected components, including isolated vertices and the empty graph, and
// the error for a bad edge.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphtraversal/connectedcomponents/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/connectedcomponents"
)

func main() {
	fmt.Println("== Connected components ==")
	edges := [][]int{{0, 1}, {1, 2}, {3, 4}}
	// Each traversal from an unvisited vertex discovers one whole component.
	cc, _ := connectedcomponents.ConnectedComponents(6, edges)
	fmt.Printf("components(n=6, %v) -> %v (5 is alone)\n", edges, cc)
	cc, _ = connectedcomponents.ConnectedComponents(3, [][]int{})
	fmt.Printf("components(n=3, no edges) -> %v\n", cc)
	cc, _ = connectedcomponents.ConnectedComponents(0, [][]int{})
	fmt.Printf("components(n=0) -> %v (empty graph)\n", cc)
	if _, err := connectedcomponents.ConnectedComponents(3, [][]int{{0, 1, 2, 3}}); err != nil {
		fmt.Printf("components(n=3, [[0 1 2 3]]) -> error: %v\n", err)
	}
}
