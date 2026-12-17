// Runnable examples for the bellmanford package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package bellmanford_test

import (
	"fmt"

	"tutorials/dsa/algorithms/shortestpath/bellmanford"
)

// Example finds the cheapest trip when some legs pay you back (negative
// cost), and prints "unreachable" for a city with no route.
func Example() {
	legs := [][]int{{0, 1, 4}, {0, 2, 5}, {1, 2, -3}, {2, 3, 2}}
	dist, err := bellmanford.BellmanFord(5, legs, true, 0)
	if err != nil {
		fmt.Println(err)
		return
	}
	for city, d := range dist {
		if d == nil {
			fmt.Println(city, "unreachable")
		} else {
			fmt.Println(city, *d)
		}
	}
	// Output:
	// 0 0
	// 1 4
	// 2 1
	// 3 3
	// 4 unreachable
}
