// Runnable examples for the graph package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package graph_test

import (
	"fmt"

	"tutorials/dsa/datastructures/graph"
)

// Example builds the same undirected graph in both representations.
func Example() {
	list, _ := graph.NewAdjacencyList(4, false)
	matrix, _ := graph.NewAdjacencyMatrix(4, false)
	for _, g := range []graph.Graph{list, matrix} {
		g.AddEdge(0, 3)
		g.AddEdge(0, 1)
		added, _ := g.AddEdge(3, 0) // the same undirected edge
		neighbors, _ := g.Neighbors(0)
		fmt.Println(added, neighbors, g.Edges(), g.EdgeCount())
	}
	_, err := list.AddEdge(2, 2)
	fmt.Println(err)
	// Output:
	// false [1 3] [[0 1] [0 3]] 2
	// false [1 3] [[0 1] [0 3]] 2
	// self-loops are not allowed: 2 -> 2
}
