package bipartitecheck_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/bipartitecheck"
)

// Example splits a chess club into two teams so that every scheduled game is
// played between the teams.
func Example() {
	games := [][]int{{0, 1}, {1, 2}, {2, 3}, {3, 0}}
	ok, _ := bipartitecheck.IsBipartite(4, games)
	teams, _ := bipartitecheck.BipartiteColoring(4, games)
	fmt.Println(ok, teams)

	triangle := [][]int{{0, 1}, {1, 2}, {2, 0}}
	ok, _ = bipartitecheck.IsBipartite(3, triangle)
	fmt.Println(ok)
	// Output:
	// true [0 1 0 1]
	// false
}
