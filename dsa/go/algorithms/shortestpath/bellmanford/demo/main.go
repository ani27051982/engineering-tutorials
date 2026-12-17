// Command demo computes shortest distances with Bellman-Ford, which
// allows negative edge weights, shows an unreachable vertex (nil) and the
// error for a negative cycle.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/shortestpath/bellmanford/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"strconv"
	"strings"

	"tutorials/dsa/algorithms/shortestpath/bellmanford"
)

func main() {
	fmt.Println("== Bellman-Ford ==")
	edges := [][]int{{0, 1, 4}, {0, 2, 5}, {1, 2, -3}, {2, 3, 4}}
	dist, _ := bellmanford.BellmanFord(5, edges, true, 0)
	fmt.Printf("edges %v, n = 5\n", edges)
	// The negative edge 1->2 makes 0->1->2 (1) cheaper than 0->2 (5).
	fmt.Printf("bellmanFord(directed, source 0) -> %s (4 unreachable)\n", show(dist))
	// n-1 rounds of relaxing every edge; one more improvement means a negative cycle.
	cyc := [][]int{{0, 1, 1}, {1, 2, -2}, {2, 1, 1}}
	if _, err := bellmanford.BellmanFord(3, cyc, true, 0); err != nil {
		fmt.Printf("bellmanFord(%v) -> error: %v\n", cyc, err)
	}
	// An undirected negative edge is a two-edge negative cycle by itself.
	if _, err := bellmanford.BellmanFord(2, [][]int{{0, 1, -1}}, false, 0); err != nil {
		fmt.Printf("bellmanFord(undirected [[0 1 -1]]) -> error: %v\n", err)
	}
}

// show prints distances with inf for unreachable vertices (nil).
func show(d []*int) string {
	parts := make([]string, len(d))
	for i, p := range d {
		if p == nil {
			parts[i] = "inf"
		} else {
			parts[i] = strconv.Itoa(*p)
		}
	}
	return "[" + strings.Join(parts, " ") + "]"
}
