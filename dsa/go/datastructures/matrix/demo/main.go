// Command demo walks through the matrix lesson: shape, add, multiply,
// transpose, clockwise rotation, spiral order and the staircase search of a
// sorted matrix, plus the shape errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/matrix/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/matrix"
)

func main() {
	fmt.Println("== Matrix ==")
	a := [][]int{{1, 2, 3}, {4, 5, 6}}
	b := [][]int{{7, 8}, {9, 10}, {11, 12}}
	r, c, _ := matrix.Shape(a)
	fmt.Printf("a = %v -> shape %dx%d\n", a, r, c)
	sum, _ := matrix.Add(a, a)
	fmt.Printf("add(a, a) -> %v\n", sum)
	// (2x3) x (3x2) gives 2x2: the inner dimensions must match.
	prod, _ := matrix.Multiply(a, b)
	fmt.Printf("multiply(a, b) -> %v\n", prod)
	tr, _ := matrix.Transpose(a)
	fmt.Printf("transpose(a) -> %v\n", tr)
	rot, _ := matrix.RotateClockwise(a)
	fmt.Printf("rotateClockwise(a) -> %v\n", rot)
	sp, _ := matrix.SpiralOrder([][]int{{1, 2, 3}, {4, 5, 6}, {7, 8, 9}})
	fmt.Printf("spiralOrder [[1 2 3] [4 5 6] [7 8 9]] -> %v\n", sp)

	// Rows and columns are sorted, so start top-right and step left or down.
	sorted := [][]int{{1, 4, 7}, {2, 5, 8}, {3, 6, 9}}
	row, col, _ := matrix.SearchSorted(sorted, 6)
	fmt.Printf("searchSorted(%v, 6) -> (%d, %d)\n", sorted, row, col)
	row, col, _ = matrix.SearchSorted(sorted, 10)
	fmt.Printf("searchSorted(..., 10) -> (%d, %d) (not found)\n", row, col)

	e, _ := matrix.SpiralOrder([][]int{})
	fmt.Printf("spiralOrder [] -> %v (empty matrix)\n", e)
	if _, err := matrix.Add(a, b); err != nil {
		fmt.Printf("add(a, b) -> error: %v\n", err)
	}
	if _, err := matrix.Transpose([][]int{{1, 2}, {3}}); err != nil {
		fmt.Printf("transpose [[1 2] [3]] -> error: %v\n", err)
	}
}
