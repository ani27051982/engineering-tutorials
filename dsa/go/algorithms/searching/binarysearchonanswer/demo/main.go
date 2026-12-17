// Command demo binary searches the answer space instead of a slice:
// integer square root, the slowest banana-eating speed and the smallest ship
// capacity, plus their input errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/searching/binarysearchonanswer/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/binarysearchonanswer"
)

func main() {
	fmt.Println("== Binary search on the answer ==")
	// The predicate r*r <= n flips from true to false once; find the last true.
	for _, n := range []int{0, 15, 16, 1_000_000} {
		r, _ := binarysearchonanswer.IntSqrt(n)
		fmt.Printf("intSqrt(%d) -> %d\n", n, r)
	}
	piles := []int{3, 6, 7, 11}
	k, _ := binarysearchonanswer.MinEatingSpeed(piles, 8)
	fmt.Printf("minEatingSpeed(%v, h=8) -> %d bananas/hour\n", piles, k)
	k, _ = binarysearchonanswer.MinEatingSpeed(piles, 4)
	fmt.Printf("minEatingSpeed(%v, h=4) -> %d (one hour per pile: the largest pile)\n", piles, k)
	w := []int{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}
	c, _ := binarysearchonanswer.ShipWithinDays(w, 5)
	fmt.Printf("shipWithinDays(%v, days=5) -> capacity %d\n", w, c)
	c, _ = binarysearchonanswer.ShipWithinDays(w, 1)
	fmt.Printf("shipWithinDays(..., days=1) -> capacity %d (the total)\n", c)

	if _, err := binarysearchonanswer.IntSqrt(-4); err != nil {
		fmt.Printf("intSqrt(-4) -> error: %v\n", err)
	}
	if _, err := binarysearchonanswer.MinEatingSpeed(piles, 3); err != nil {
		fmt.Printf("minEatingSpeed(%v, h=3) -> error: %v\n", piles, err)
	}
}
