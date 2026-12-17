// Command demo runs quick sort on a small slice, on already sorted
// input (the case that breaks a naive first-element pivot) and on many
// duplicates.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/quicksort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/quicksort"
)

func main() {
	fmt.Println("== Quick sort ==")
	in := []int{10, 80, 30, 90, 40, 50, 70}
	fmt.Printf("quickSort(%v) -> %v\n", in, quicksort.QuickSort(in))
	sorted := make([]int, 2000)
	for i := range sorted {
		sorted[i] = i
	}
	// A good pivot choice keeps sorted input at O(n log n) and the stack shallow.
	out := quicksort.QuickSort(sorted)
	fmt.Printf("quickSort(0..1999 already sorted) -> first %v, last %d\n", out[:3], out[len(out)-1])
	fmt.Printf("quickSort([2 2 1 2 1 2]) -> %v (many duplicates)\n", quicksort.QuickSort([]int{2, 2, 1, 2, 1, 2}))
	fmt.Printf("quickSort(strings) -> %v\n", quicksort.QuickSort([]string{"kiwi", "apple", "mango"}))
	fmt.Printf("quickSort([]) -> %v (empty input)\n", quicksort.QuickSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
