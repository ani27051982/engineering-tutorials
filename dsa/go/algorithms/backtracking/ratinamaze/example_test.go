// Runnable examples for the ratinamaze package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package ratinamaze_test

import (
	"fmt"

	"tutorials/dsa/algorithms/backtracking/ratinamaze"
)

// Example finds both paths through a small maze and draws the first.
func Example() {
	maze := [][]int{
		{1, 0, 0, 0},
		{1, 1, 0, 1},
		{1, 1, 0, 0},
		{0, 1, 1, 1},
	}
	paths, err := ratinamaze.RatInMaze(maze)
	fmt.Println(paths, err)
	fmt.Println(ratinamaze.Render(maze, paths[0]))
	// Output:
	// [DDRDRR DRDDRR] <nil>
	// *###
	// *.#.
	// **##
	// #***
}
