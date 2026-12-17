// Command demo runs counting sort on small integers including
// negatives, and the stable CountingSortByKey on records.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/countingsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/countingsort"
)

type grade struct {
	student string
	score   int
}

func main() {
	fmt.Println("== Counting sort ==")
	in := []int{4, 2, 2, 8, 3, 3, 1}
	fmt.Printf("countingSort(%v) -> %v\n", in, countingsort.CountingSort(in))
	// Counts are offset by the minimum, so negative values work.
	fmt.Printf("countingSort([-2 3 -5 0 3]) -> %v\n", countingsort.CountingSort([]int{-2, 3, -5, 0, 3}))
	gs := []grade{{"Ana", 90}, {"Bo", 85}, {"Cy", 90}, {"Di", 85}}
	byScore := countingsort.CountingSortByKey(gs, func(g grade) int { return g.score })
	fmt.Printf("countingSortByKey by score -> %v (stable)\n", byScore)
	fmt.Printf("countingSort([]) -> %v (empty input)\n", countingsort.CountingSort([]int{}))
	fmt.Println("errors -> none, but memory grows with max - min, so keep the value range small")
}
