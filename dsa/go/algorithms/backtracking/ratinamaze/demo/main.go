// Command demo finds every path a rat can take from the top-left to
// the bottom-right of a maze, draws one of them, and shows a blocked maze
// and the invalid-grid errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/backtracking/ratinamaze/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/ratinamaze"
)

func main() {
	fmt.Println("== Rat in a maze ==")
	maze := [][]int{
		{1, 0, 0, 0},
		{1, 1, 0, 1},
		{1, 1, 0, 0},
		{0, 1, 1, 1},
	}
	// A cell is marked while on the path and unmarked when the search backs out.
	paths, _ := ratinamaze.RatInMaze(maze)
	fmt.Printf("ratInMaze(1 = open) -> %v\n", paths)
	fmt.Printf("path %s drawn:\n%s\n", paths[0], ratinamaze.Render(maze, paths[0]))
	blocked, _ := ratinamaze.RatInMaze([][]int{{1, 0}, {0, 1}})
	fmt.Printf("ratInMaze([[1 0] [0 1]]) -> %v (no way through)\n", blocked)
	if _, err := ratinamaze.RatInMaze([][]int{{1, 2}, {1, 1}}); err != nil {
		fmt.Printf("ratInMaze(cell 2) -> error: %v\n", err)
	}
	if _, err := ratinamaze.RatInMaze([][]int{}); err != nil {
		fmt.Printf("ratInMaze([]) -> error: %v\n", err)
	}
}
