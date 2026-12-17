// Command demo runs insertion sort on a small slice, shows the fast
// nearly-sorted case, and InsertionSortFunc with a custom (descending)
// comparison.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/insertionsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"strings"

	"tutorials/dsa/algorithms/sorting/insertionsort"
)

func main() {
	fmt.Println("== Insertion sort ==")
	in := []int{12, 11, 13, 5, 6}
	fmt.Printf("insertionSort(%v) -> %v\n", in, insertionsort.InsertionSort(in))
	// Each element shifts left only past larger ones, so nearly sorted input is O(n).
	fmt.Printf("insertionSort([1 2 4 3 5]) -> %v (one shift)\n", insertionsort.InsertionSort([]int{1, 2, 4, 3, 5}))
	desc := insertionsort.InsertionSortFunc([]int{3, 1, 2}, func(a, b int) int { return b - a })
	fmt.Printf("insertionSortFunc descending([3 1 2]) -> %v\n", desc)
	words := insertionsort.InsertionSortFunc([]string{"b", "A", "c", "a"}, func(a, b string) int {
		return strings.Compare(strings.ToLower(a), strings.ToLower(b))
	})
	fmt.Printf("insertionSortFunc case-insensitive([b A c a]) -> %v (stable: A stays before a)\n", words)
	fmt.Printf("insertionSort([]) -> %v (empty input)\n", insertionsort.InsertionSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
