// Runnable examples for the dijkstra package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package dijkstra_test

import (
	"fmt"

	"tutorials/dsa/algorithms/shortestpath/dijkstra"
)

// Example finds the quickest travel time from town 0 to every other town.
func Example() {
	// Two-way roads with travel times in minutes; town 3 has no roads.
	roads := [][]int{{0, 1, 10}, {0, 2, 3}, {2, 1, 4}}
	dist, _ := dijkstra.Dijkstra(4, roads, false, 0)
	fmt.Println(dist)
	// Output:
	// [0 7 3 -1]
}
