// Command demo multiplies matrices with Strassen's seven-product
// recursion, checks a non-square product, and shows the dimension-mismatch
// error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/divideandconquer/strassen/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/strassen"
)

func main() {
	fmt.Println("== Strassen matrix multiplication ==")
	a := [][]int{{1, 2}, {3, 4}}
	b := [][]int{{5, 6}, {7, 8}}
	// Seven block products instead of eight: O(n^2.81) instead of O(n^3).
	p, _ := strassen.Strassen(a, b)
	fmt.Printf("strassen(%v, %v) -> %v\n", a, b, p)
	// Non-square operands are zero-padded to a power of two, then trimmed back.
	c := [][]int{{1, 2, 3}, {4, 5, 6}}
	d := [][]int{{7, 8}, {9, 10}, {11, 12}}
	p, _ = strassen.Strassen(c, d)
	fmt.Printf("strassen(2x3 %v, 3x2 %v) -> %v\n", c, d, p)
	p, _ = strassen.Strassen([][]int{{3}}, [][]int{{-4}})
	fmt.Printf("strassen([[3]], [[-4]]) -> %v (1x1)\n", p)
	if _, err := strassen.Strassen(c, c); err != nil {
		fmt.Printf("strassen(2x3, 2x3) -> error: %v\n", err)
	}
}
