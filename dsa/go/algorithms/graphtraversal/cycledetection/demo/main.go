// Command demo checks graphs for cycles, showing that the same
// edges can be a cycle when undirected but not when directed, and the error
// for an edge to a missing vertex.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/graphtraversal/cycledetection/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/cycledetection"
)

func main() {
	fmt.Println("== Cycle detection ==")
	tri := [][]int{{0, 1}, {1, 2}, {0, 2}}
	c, _ := cycledetection.HasCycle(3, tri, false)
	fmt.Printf("hasCycle(%v, undirected) -> %v (0-1-2-0)\n", tri, c)
	// Directed: 0->1->2 and 0->2 never return to 0, so no cycle.
	c, _ = cycledetection.HasCycle(3, tri, true)
	fmt.Printf("hasCycle(%v, directed) -> %v (two routes from 0 to 2, but no way back)\n", tri, c)
	loop := [][]int{{0, 1}, {1, 2}, {2, 0}}
	c, _ = cycledetection.HasCycle(3, loop, true)
	fmt.Printf("hasCycle(%v, directed) -> %v\n", loop, c)
	path := [][]int{{0, 1}, {1, 2}}
	c, _ = cycledetection.HasCycle(3, path, false)
	fmt.Printf("hasCycle(%v, undirected) -> %v (a tree; the edge back to the parent does not count)\n", path, c)
	if _, err := cycledetection.HasCycle(2, [][]int{{0, 5}}, false); err != nil {
		fmt.Printf("hasCycle(n=2, [[0 5]]) -> error: %v\n", err)
	}
}
