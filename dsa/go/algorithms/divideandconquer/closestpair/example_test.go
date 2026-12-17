// Runnable examples for the closestpair package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package closestpair_test

import (
	"fmt"

	"tutorials/dsa/algorithms/divideandconquer/closestpair"
)

// Example: (2, 3) and (3, 4) are sqrt(2) apart, so the squared distance is 2.
func Example() {
	pts := []closestpair.Point{{2, 3}, {12, 30}, {40, 50}, {5, 1}, {12, 10}, {3, 4}}
	d2, err := closestpair.ClosestPair(pts)
	fmt.Println(d2, err)
	// Output:
	// 2 <nil>
}
