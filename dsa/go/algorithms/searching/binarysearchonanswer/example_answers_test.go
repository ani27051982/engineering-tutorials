// Unit tests for the binarysearchonanswer package: example answers.
//
// Author: Animesh Kumar Dubey

package binarysearchonanswer_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/binarysearchonanswer"
)

// ExampleShipWithinDays finds the smallest truck that delivers ten parcels,
// in order, within five days.
func ExampleShipWithinDays() {
	capacity, err := binarysearchonanswer.ShipWithinDays([]int{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, 5)
	fmt.Println(capacity, err)
	// Output:
	// 15 <nil>
}

// ExampleMinEatingSpeed finds the slowest pace that still finishes every
// pile of bananas within eight hours.
func ExampleMinEatingSpeed() {
	speed, err := binarysearchonanswer.MinEatingSpeed([]int{3, 6, 7, 11}, 8)
	fmt.Println(speed, err)
	// Output:
	// 4 <nil>
}
