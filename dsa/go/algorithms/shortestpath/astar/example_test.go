package astar_test

import (
	"fmt"

	"tutorials/dsa/algorithms/shortestpath/astar"
)

// Example finds the shortest walk through a small warehouse ('#' = shelf).
func Example() {
	floor := []string{
		"....",
		".##.",
		".#..",
		"....",
	}
	steps, err := astar.AStarGrid(floor, [2]int{0, 0}, [2]int{2, 2})
	fmt.Println(steps, err)
	// Output:
	// 6 <nil>
}
