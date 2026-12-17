// Runnable examples for the ternarysearch package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package ternarysearch_test

import (
	"fmt"

	"tutorials/dsa/algorithms/searching/ternarysearch"
)

// Example finds the hour with the most visitors on a day whose traffic rises
// to one peak and then falls.
func Example() {
	visitors := []int{3, 9, 20, 41, 66, 58, 30, 12}
	hour, err := ternarysearch.TernarySearch(visitors)
	fmt.Println(hour, err)
	// Output:
	// 4 <nil>
}
