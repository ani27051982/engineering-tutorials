// Command demo walks through the graph lesson: the same small graph stored as
// an adjacency list and as an adjacency matrix, a directed graph with in- and
// out-degrees, and the errors for a bad vertex and a self-loop.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/graph/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/graph"
)

func main() {
	list, _ := graph.NewAdjacencyList(4, false)
	matrix, _ := graph.NewAdjacencyMatrix(4, false)
	// Both types satisfy graph.Graph, so one function drives both.
	run("Graph: adjacency list (undirected)", list)
	fmt.Println()
	run("Graph: adjacency matrix (undirected)", matrix)

	fmt.Println()
	fmt.Println("== Graph: directed adjacency list ==")
	d, _ := graph.NewAdjacencyList(3, true)
	d.AddEdge(0, 1)
	d.AddEdge(0, 2)
	d.AddEdge(1, 2)
	out0, _ := d.Degree(0)
	in2, _ := d.InDegree(2)
	back, _ := d.HasEdge(1, 0)
	fmt.Printf("addEdge 0->1, 0->2, 1->2 -> edges %v\n", d.Edges())
	fmt.Printf("degree(0) out -> %d, inDegree(2) -> %d, hasEdge(1, 0) -> %v (direction matters)\n", out0, in2, back)

	if _, err := graph.NewAdjacencyList(-1, false); err != nil {
		fmt.Printf("newAdjacencyList(-1) -> error: %v\n", err)
	}
}

func run(title string, g graph.Graph) {
	fmt.Printf("== %s ==\n", title)
	for _, e := range [][2]int{{0, 1}, {0, 2}, {1, 2}, {2, 3}} {
		g.AddEdge(e[0], e[1])
	}
	fmt.Printf("addEdge 0-1, 0-2, 1-2, 2-3 -> %d vertices, %d edges %v\n", g.VertexCount(), g.EdgeCount(), g.Edges())
	n2, _ := g.Neighbors(2)
	deg, _ := g.Degree(2)
	fmt.Printf("neighbors(2) -> %v, degree(2) -> %d\n", n2, deg)
	dup, _ := g.AddEdge(1, 0)
	fmt.Printf("addEdge(1, 0) again -> %v (undirected: same edge as 0-1)\n", dup)
	rm, _ := g.RemoveEdge(0, 2)
	has, _ := g.HasEdge(2, 0)
	fmt.Printf("removeEdge(0, 2) -> %v, hasEdge(2, 0) -> %v\n", rm, has)
	if _, err := g.AddEdge(1, 1); err != nil {
		fmt.Printf("addEdge(1, 1) -> error: %v\n", err)
	}
	if _, err := g.Neighbors(9); err != nil {
		fmt.Printf("neighbors(9) -> error: %v\n", err)
	}
}
