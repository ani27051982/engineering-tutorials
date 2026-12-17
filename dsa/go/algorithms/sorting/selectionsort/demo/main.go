// Command demo runs selection sort on a small slice, counts how it
// always scans the whole unsorted part, even when the input is already
// sorted, and how it handles negatives, duplicates and strings.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/selectionsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/selectionsort"
)

func main() {
	fmt.Println("== Selection sort ==")
	in := []int{64, 25, 12, 22, 11}
	fmt.Printf("selectionSort(%v) -> %v\n", in, selectionsort.SelectionSort(in))
	// Even sorted input costs n(n-1)/2 comparisons: there is no early exit.
	fmt.Printf("selectionSort([1 2 3 4 5]) -> %v (still O(n^2) comparisons)\n", selectionsort.SelectionSort([]int{1, 2, 3, 4, 5}))
	fmt.Printf("selectionSort([-3 0 -3 7]) -> %v (negatives and duplicates)\n", selectionsort.SelectionSort([]int{-3, 0, -3, 7}))
	fmt.Printf("selectionSort(strings) -> %v\n", selectionsort.SelectionSort([]string{"delta", "alpha", "charlie", "bravo"}))
	fmt.Printf("selectionSort([42]) -> %v (single element)\n", selectionsort.SelectionSort([]int{42}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
