// Command demo finds the cheapest order to multiply a chain of
// matrices and its parenthesisation, the one-matrix edge case and the
// errors for too few or non-positive dimensions.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/dynamicprogramming/matrixchainmultiplication/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/matrixchainmultiplication"
)

func main() {
	fmt.Println("== Matrix chain multiplication ==")
	// dims [10 30 5 60] means A1 is 10x30, A2 is 30x5, A3 is 5x60.
	// (A1A2)A3 costs 1500 + 3000 = 4500; A1(A2A3) costs 9000 + 18000.
	for _, dims := range [][]int{{10, 30, 5, 60}, {40, 20, 30, 10, 30}, {5, 10}} {
		r, _ := matrixchainmultiplication.MatrixChain(dims)
		fmt.Printf("matrixChain(%v) -> cost %d, order %s\n", dims, r.Cost, r.Parenthesization)
	}
	if _, err := matrixchainmultiplication.MatrixChain([]int{7}); err != nil {
		fmt.Printf("matrixChain([7]) -> error: %v\n", err)
	}
	if _, err := matrixchainmultiplication.MatrixChain([]int{3, 0, 4}); err != nil {
		fmt.Printf("matrixChain([3 0 4]) -> error: %v\n", err)
	}
}
