// Command demo runs bucket sort on evenly spread integers, on a
// skewed input, and the stable BucketSortByKey on records.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/bucketsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/bucketsort"
)

type item struct {
	name   string
	weight int
}

func main() {
	fmt.Println("== Bucket sort ==")
	in := []int{42, 32, 33, 52, 37, 47, 51}
	// n buckets split [min, max] evenly; each bucket is insertion-sorted.
	fmt.Printf("bucketSort(%v) -> %v\n", in, bucketsort.BucketSort(in))
	// Skewed values pile into one bucket: still correct, just slower.
	fmt.Printf("bucketSort([1 2 3 1000]) -> %v (skewed)\n", bucketsort.BucketSort([]int{1, 2, 3, 1000}))
	fmt.Printf("bucketSort([7 7 7]) -> %v (all equal)\n", bucketsort.BucketSort([]int{7, 7, 7}))
	items := []item{{"x", 3}, {"y", 1}, {"z", 3}}
	fmt.Printf("bucketSortByKey by weight -> %v (stable)\n", bucketsort.BucketSortByKey(items, func(i item) int { return i.weight }))
	fmt.Printf("bucketSort([]) -> %v (empty input)\n", bucketsort.BucketSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
