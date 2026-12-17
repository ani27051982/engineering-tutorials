// Command demo runs merge sort on a small slice, shows that it is
// stable through MergeSortFunc, and that sorted and empty inputs are fine.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/mergesort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"cmp"
	"fmt"

	"tutorials/dsa/algorithms/sorting/mergesort"
)

type task struct {
	name     string
	priority int
}

func main() {
	fmt.Println("== Merge sort ==")
	in := []int{38, 27, 43, 3, 9, 82, 10}
	// Split in halves, sort each, merge: always O(n log n).
	fmt.Printf("mergeSort(%v) -> %v\n", in, mergesort.MergeSort(in))
	fmt.Printf("mergeSort([5 4 3 2 1]) -> %v (reverse order is no worse)\n", mergesort.MergeSort([]int{5, 4, 3, 2, 1}))
	tasks := []task{{"deploy", 2}, {"test", 1}, {"docs", 2}, {"lint", 1}}
	sorted := mergesort.MergeSortFunc(tasks, func(a, b task) int { return cmp.Compare(a.priority, b.priority) })
	// The merge takes from the left half on ties, which keeps it stable.
	fmt.Printf("mergeSortFunc by priority -> %v (stable)\n", sorted)
	fmt.Printf("mergeSort([]) -> %v (empty input)\n", mergesort.MergeSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
