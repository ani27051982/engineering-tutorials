// Command demo runs LSD radix sort on integers with different digit
// counts and negatives, and the stable RadixSortByKey on records.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/radixsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/radixsort"
)

type order struct {
	id    string
	cents int
}

func main() {
	fmt.Println("== Radix sort ==")
	in := []int{170, 45, 75, 90, 802, 24, 2, 66}
	// One stable counting pass per decimal digit, ones digit first.
	fmt.Printf("radixSort(%v) -> %v\n", in, radixsort.RadixSort(in))
	fmt.Printf("radixSort([-15 3 -2 40]) -> %v (negatives)\n", radixsort.RadixSort([]int{-15, 3, -2, 40}))
	os := []order{{"a", 1250}, {"b", 99}, {"c", 1250}, {"d", 5}}
	fmt.Printf("radixSortByKey by cents -> %v (stable)\n", radixsort.RadixSortByKey(os, func(o order) int { return o.cents }))
	fmt.Printf("radixSort([]) -> %v (empty input)\n", radixsort.RadixSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
