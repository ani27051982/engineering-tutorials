// Command demo finds shortest path lengths on a grid with walls
// using A* and the Manhattan heuristic, shows a goal behind walls (-1) and
// the error for a cell outside the grid.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/shortestpath/astar/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/shortestpath/astar"
)

func main() {
	fmt.Println("== A* search ==")
	grid := []string{
		"....#",
		".##.#",
		"...#.",
		"#....",
	}
	for _, row := range grid {
		fmt.Println("  " + row)
	}
	// h = |dr| + |dc| never overestimates, so the first time the goal is
	// popped its length is optimal.
	n, _ := astar.AStarGrid(grid, [2]int{0, 0}, [2]int{3, 4})
	fmt.Printf("aStar((0,0) -> (3,4)) -> %d moves\n", n)
	n, _ = astar.AStarGrid(grid, [2]int{0, 0}, [2]int{0, 3})
	fmt.Printf("aStar((0,0) -> (0,3)) -> %d moves\n", n)
	n, _ = astar.AStarGrid(grid, [2]int{2, 2}, [2]int{2, 2})
	fmt.Printf("aStar((2,2) -> (2,2)) -> %d (start is the goal)\n", n)
	walled := []string{".#.", "##.", "..."}
	n, _ = astar.AStarGrid(walled, [2]int{0, 0}, [2]int{2, 2})
	fmt.Printf("aStar(%v, (0,0) -> (2,2)) -> %d (walled in: no path)\n", walled, n)
	if _, err := astar.AStarGrid(grid, [2]int{0, 0}, [2]int{9, 9}); err != nil {
		fmt.Printf("aStar(goal (9,9)) -> error: %v\n", err)
	}
}
