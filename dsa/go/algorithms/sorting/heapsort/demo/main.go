// Command demo runs heap sort on a small slice, on reverse-sorted
// input and on strings, showing its O(n log n) worst case and O(1) extra space.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/heapsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/heapsort"
)

func main() {
	fmt.Println("== Heap sort ==")
	in := []int{12, 11, 13, 5, 6, 7}
	// Build a max-heap, then repeatedly swap the maximum to the end.
	fmt.Printf("heapSort(%v) -> %v\n", in, heapsort.HeapSort(in))
	fmt.Printf("heapSort([9 8 7 6 5 4]) -> %v (reverse order, still O(n log n))\n", heapsort.HeapSort([]int{9, 8, 7, 6, 5, 4}))
	fmt.Printf("heapSort([3 -1 3 0]) -> %v (negatives and duplicates)\n", heapsort.HeapSort([]int{3, -1, 3, 0}))
	fmt.Printf("heapSort(strings) -> %v\n", heapsort.HeapSort([]string{"oak", "elm", "ash"}))
	fmt.Printf("heapSort([]) -> %v (empty input)\n", heapsort.HeapSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
