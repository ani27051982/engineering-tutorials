// Command demo places n queens so that none attack each other,
// prints the solutions for n = 4 as boards, counts solutions for larger n,
// and shows the boards with no solution and the negative-n error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/backtracking/nqueens/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"strings"

	"tutorials/dsa/algorithms/backtracking/nqueens"
)

func main() {
	fmt.Println("== N-Queens ==")
	sols, _ := nqueens.NQueensSolutions(4)
	fmt.Printf("nQueensSolutions(4) -> %v (column of the queen in each row)\n", sols)
	for _, row := range board(sols[0]) {
		fmt.Println("  " + row)
	}
	// Pruning: a column or diagonal already attacked is never tried deeper.
	for _, n := range []int{1, 2, 3, 6, 8} {
		c, _ := nqueens.NQueensCount(n)
		fmt.Printf("nQueensCount(%d) -> %d\n", n, c)
	}
	if _, err := nqueens.NQueensCount(-1); err != nil {
		fmt.Printf("nQueensCount(-1) -> error: %v\n", err)
	}
}

// board draws one solution with Q for a queen and . for an empty square.
func board(cols []int) []string {
	rows := make([]string, len(cols))
	for r, c := range cols {
		rows[r] = strings.Repeat(".", c) + "Q" + strings.Repeat(".", len(cols)-c-1)
	}
	return rows
}
