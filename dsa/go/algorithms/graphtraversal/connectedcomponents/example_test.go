// Runnable examples for the connectedcomponents package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package connectedcomponents_test

import (
	"fmt"

	"tutorials/dsa/algorithms/graphtraversal/connectedcomponents"
)

// Example groups people into friend circles.
func Example() {
	// 0..5 are people; an edge means "are friends".
	friendships := [][]int{{0, 1}, {1, 2}, {3, 4}}
	circles, _ := connectedcomponents.ConnectedComponents(6, friendships)
	fmt.Println(circles)
	// Output:
	// [[0 1 2] [3 4] [5]]
}
