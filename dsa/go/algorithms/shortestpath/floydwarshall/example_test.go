// Runnable examples for the floydwarshall package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package floydwarshall_test

import (
	"fmt"

	"tutorials/dsa/algorithms/shortestpath/floydwarshall"
)

// Example builds a distance table between three towns joined by two-way
// roads.
func Example() {
	roads := [][]int{{0, 1, 4}, {1, 2, 1}, {0, 2, 7}}
	table, _ := floydwarshall.FloydWarshall(3, roads, false)
	for _, row := range table {
		values := make([]int, len(row))
		for j, d := range row {
			values[j] = *d // every town is reachable here; nil would mean "no route"
		}
		fmt.Println(values)
	}
	// Output:
	// [0 4 5]
	// [4 0 1]
	// [5 1 0]
}
