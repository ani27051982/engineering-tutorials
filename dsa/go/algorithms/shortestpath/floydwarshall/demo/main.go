// Command demo computes all-pairs shortest distances with
// Floyd-Warshall, shows unreachable pairs (inf) and the error for a negative
// cycle.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/shortestpath/floydwarshall/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"strconv"
	"strings"

	"tutorials/dsa/algorithms/shortestpath/floydwarshall"
)

func main() {
	fmt.Println("== Floyd-Warshall ==")
	edges := [][]int{{0, 1, 3}, {1, 2, 1}, {0, 2, 6}, {2, 0, 2}}
	fmt.Printf("edges %v, n = 4 (vertex 3 has no edges)\n", edges)
	// Round k allows vertex k as an intermediate stop on every path.
	d, _ := floydwarshall.FloydWarshall(4, edges, true)
	for i, row := range d {
		fmt.Printf("dist from %d -> %s\n", i, show(row))
	}
	cyc := [][]int{{0, 1, 1}, {1, 0, -2}}
	if _, err := floydwarshall.FloydWarshall(2, cyc, true); err != nil {
		fmt.Printf("floydWarshall(%v) -> error: %v\n", cyc, err)
	}
}

// show prints one row of the distance matrix with inf for nil.
func show(row []*int) string {
	parts := make([]string, len(row))
	for i, p := range row {
		if p == nil {
			parts[i] = "inf"
		} else {
			parts[i] = strconv.Itoa(*p)
		}
	}
	return "[" + strings.Join(parts, " ") + "]"
}
