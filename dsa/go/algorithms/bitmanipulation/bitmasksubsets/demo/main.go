// Command demo lists every subset by counting a bitmask from 0 to
// 2^n - 1 (bit i set means items[i] is in), shows the masks, the empty input
// and the too-many-items error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/bitmanipulation/bitmasksubsets/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/bitmasksubsets"
)

func main() {
	fmt.Println("== Bitmask subsets ==")
	items := []int{1, 2, 3}
	ss, _ := bitmasksubsets.BitmaskSubsets(items)
	for mask, s := range ss {
		fmt.Printf("mask %03b -> %v\n", mask, s)
	}
	e, _ := bitmasksubsets.BitmaskSubsets([]int{})
	fmt.Printf("bitmaskSubsets([]) -> %v\n", e)
	// 2^n subsets grows fast, so the lesson caps n at MaxItems.
	tooMany := make([]int, bitmasksubsets.MaxItems+1)
	if _, err := bitmasksubsets.BitmaskSubsets(tooMany); err != nil {
		fmt.Printf("bitmaskSubsets(%d items) -> error: %v\n", len(tooMany), err)
	}
}
