// Runnable examples for the cycledetection package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package cycledetection_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/cycledetection"
)

// Example checks build steps for a circular dependency.
func Example() {
	// 0 = fetch, 1 = compile, 2 = test, 3 = package
	steps := [][]int{{0, 1}, {1, 2}, {2, 3}}
	ok, _ := cycledetection.HasCycle(4, steps, true)
	fmt.Println(ok)
	bad, _ := cycledetection.HasCycle(4, append(steps, []int{3, 1}), true)
	fmt.Println(bad)
	// Output:
	// false
	// true
}
