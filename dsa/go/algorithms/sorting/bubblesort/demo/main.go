// Command demo runs bubble sort on a small slice, shows that the input
// is not modified, that an already sorted slice and an empty slice are fine,
// and that BubbleSortFunc is stable for records with equal keys.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/bubblesort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"cmp"
	"fmt"

	"tutorials/dsa/algorithms/sorting/bubblesort"
)

type person struct {
	name string
	age  int
}

func main() {
	fmt.Println("== Bubble sort ==")
	in := []int{5, 1, 4, 2, 8}
	out := bubblesort.BubbleSort(in)
	// The sort returns a new slice, so the caller's data is untouched.
	fmt.Printf("bubbleSort(%v) -> %v (input still %v)\n", []int{5, 1, 4, 2, 8}, out, in)
	// A pass with no swaps ends the sort early: the O(n) best case.
	fmt.Printf("bubbleSort([1 2 3 4 5]) -> %v (one pass, no swaps)\n", bubblesort.BubbleSort([]int{1, 2, 3, 4, 5}))
	fmt.Printf("bubbleSort(strings) -> %v\n", bubblesort.BubbleSort([]string{"pear", "apple", "fig"}))
	fmt.Printf("bubbleSort([]) -> %v (empty input)\n", bubblesort.BubbleSort([]int{}))

	people := []person{{"Ana", 30}, {"Bo", 25}, {"Cy", 30}, {"Di", 25}}
	byAge := bubblesort.BubbleSortFunc(people, func(a, b person) int { return cmp.Compare(a.age, b.age) })
	fmt.Printf("bubbleSortFunc by age -> %v (stable: Bo before Di, Ana before Cy)\n", byAge)
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
