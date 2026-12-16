package graph_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graph"
)

// Example orders tasks with dependencies and finds the cheapest route.
func Example() {
	// Task dependencies: 0 "fetch" -> 1 "build" -> 2 "test", 0 -> 2.
	tasks, _ := graph.New(3, true)
	_ = tasks.AddEdge(0, 1)
	_ = tasks.AddEdge(1, 2)
	_ = tasks.AddEdge(0, 2)
	order, _ := tasks.TopologicalSort()
	fmt.Println(order)

	// Road map with travel times in minutes.
	roads, _ := graph.New(4, false)
	_ = roads.AddWeightedEdge(0, 1, 10)
	_ = roads.AddWeightedEdge(0, 2, 3)
	_ = roads.AddWeightedEdge(2, 1, 4)
	dist, _ := roads.Dijkstra(0)
	fmt.Println(dist) // vertex 3 has no roads: -1
	// Output:
	// [0 1 2]
	// [0 7 3 -1]
}
