// Runnable examples for the exponentialsearch package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package exponentialsearch_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/exponentialsearch"
)

// Example finds a recent event in a long, sorted log of timestamps; only a
// handful of elements near the front are ever touched.
func Example() {
	timestamps := make([]int, 1_000_000)
	for i := range timestamps {
		timestamps[i] = 100 + 5*i
	}
	fmt.Println(exponentialsearch.ExponentialSearch(timestamps, 135))
	// Output:
	// 7
}
